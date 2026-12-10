package com.fromwau.kern.exec

import java.io.File
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.invoke.MethodHandle

// glibc's layout on x86_64 and aarch64: a struct sigaction is the handler, a 128-byte sigset_t, the flags and the
// restorer, 152 bytes in all.
private const val SIGACTION_BYTES = 152L
private const val SIGSET_BYTES = 128L
private const val SIG_IGN = 1L
private const val SIG_BLOCK = 0
private const val SIG_SETMASK = 2

private val linker = Linker.nativeLinker()

// Before glibc 2.34 pthread_sigmask lives in libpthread, which the JDK's default lookup leaves out.
private val libpthread by lazy { SymbolLookup.libraryLookup("libpthread.so.0", Arena.global()) }

private fun handle(
    name: String,
    descriptor: FunctionDescriptor,
): MethodHandle = linker.downcallHandle(
    linker.defaultLookup().find(name).or { libpthread.find(name) }.orElseThrow(),
    descriptor,
)

private val sigaction = handle("sigaction", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS))
private val pthreadSigmask = handle("pthread_sigmask", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS))

actual fun <T> withSignalIgnored(
    signal: Int,
    block: () -> T,
): T = Arena.ofConfined().use { arena ->
    val ignore = arena.allocate(SIGACTION_BYTES, 8)
    ignore.set(JAVA_LONG, 0, SIG_IGN)
    val previous = arena.allocate(SIGACTION_BYTES, 8)
    check(sigaction.invokeWithArguments(signal, ignore, previous) as Int == 0) { "sigaction $signal failed" }
    try {
        block()
    } finally {
        sigaction.invokeWithArguments(signal, previous, MemorySegment.NULL)
    }
}

actual fun <T> withSignalBlocked(
    signal: Int,
    block: () -> T,
): T = Arena.ofConfined().use { arena ->
    val blocked = arena.allocate(SIGSET_BYTES, 8)
    blocked.set(JAVA_BYTE, (signal - 1) / 8L, (1 shl (signal - 1) % 8).toByte())
    val previous = arena.allocate(SIGSET_BYTES, 8)
    check(pthreadSigmask.invokeWithArguments(SIG_BLOCK, blocked, previous) as Int == 0) { "pthread_sigmask failed" }
    try {
        check(threadBlocks(signal)) { "signal $signal is still unblocked on this thread" }
        block()
    } finally {
        pthreadSigmask.invokeWithArguments(SIG_SETMASK, previous, MemorySegment.NULL)
    }
}

private fun threadBlocks(signal: Int): Boolean =
    File("/proc/thread-self/status").readText().signalMask("SigBlk").has(signal)
