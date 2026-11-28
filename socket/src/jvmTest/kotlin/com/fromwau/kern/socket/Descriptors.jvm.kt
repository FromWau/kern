package com.fromwau.kern.socket

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path

private val linker = Linker.nativeLinker()

private fun libc(
    name: String,
    descriptor: FunctionDescriptor,
    vararg options: Linker.Option,
) = linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

private val pipe2 = libc("pipe2", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))
private val write = libc("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
private val read = libc("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG))
private val fcntl = libc(
    "fcntl",
    FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT),
    Linker.Option.firstVariadicArg(2),
)

private const val O_CLOEXEC = 0x80000
private const val F_GETFD = 1
private const val FD_CLOEXEC = 1

internal actual fun pipe(): Pair<OwnedFd, OwnedFd> = Arena.ofConfined().use { arena ->
    val ends = arena.allocate(JAVA_INT, 2)
    check(pipe2.invoke(ends, O_CLOEXEC) as Int == 0) { "pipe2 failed" }
    OwnedFd(ends.getAtIndex(JAVA_INT, 0)) to OwnedFd(ends.getAtIndex(JAVA_INT, 1))
}

internal actual fun OwnedFd.writeAll(bytes: ByteArray) {
    Arena.ofConfined().use { arena ->
        val data = arena.allocate(bytes.size.toLong()).copyFrom(MemorySegment.ofArray(bytes))
        check(write.invoke(number, data, bytes.size.toLong()) as Long == bytes.size.toLong()) { "write failed" }
    }
}

internal actual fun OwnedFd.readExactly(count: Int): ByteArray = Arena.ofConfined().use { arena ->
    val data = arena.allocate(count.toLong())
    var got = 0L
    while (got < count) {
        val read = read.invoke(number, data.asSlice(got), count - got) as Long
        check(read > 0) { "read failed after $got bytes" }
        got += read
    }
    data.toArray(JAVA_BYTE)
}

internal actual fun openFileOf(number: Int): String? = try {
    Files.readSymbolicLink(Path.of("/proc/self/fd/$number")).toString()
} catch (_: NoSuchFileException) {
    null
}

internal actual fun isCloseOnExec(number: Int): Boolean {
    val flags = fcntl.invoke(number, F_GETFD) as Int
    check(flags >= 0) { "fcntl failed on $number" }
    return flags and FD_CLOEXEC != 0
}

internal actual fun pollerThreads(): Int =
    Thread.getAllStackTraces().keys.count { it.name == POLLER_THREAD_NAME && it.isAlive }
