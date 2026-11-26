@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import kotlinx.cinterop.CFunction
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.SA_SIGINFO
import platform.posix.SIG_BLOCK
import platform.posix.SIG_DFL
import platform.posix.SIG_IGN
import platform.posix.SIG_SETMASK
import platform.posix.pthread_sigmask
import platform.posix.sigaction
import platform.posix.sigaddset
import platform.posix.sigemptyset
import platform.posix.sigismember
import platform.posix.sigset_t

actual fun <T> withSignalIgnored(
    signal: Int,
    block: () -> T,
): T = withSignalAction(signal, SIG_IGN, block)

/** Runs [block] with [signal] at its default action in this whole process, then puts back the action it had. */
fun <T> withSignalDefault(
    signal: Int,
    block: () -> T,
): T = withSignalAction(signal, SIG_DFL, block)

/** [withSignalIgnored], with the ignore set by an action that carries `SA_SIGINFO`. */
fun <T> withSignalIgnoredAsThreeArguments(
    signal: Int,
    block: () -> T,
): T = withSignalAction(signal, SIG_IGN, block, SA_SIGINFO)

private fun <T> withSignalAction(
    signal: Int,
    handler: CPointer<CFunction<(Int) -> Unit>>?,
    block: () -> T,
    flags: Int = 0,
): T = memScoped {
    val action = alloc<sigaction>()
    action.__sigaction_handler.sa_handler = handler
    action.sa_flags = flags
    sigemptyset(action.sa_mask.ptr)
    val previous = alloc<sigaction>()
    check(sigaction(signal, action.ptr, previous.ptr) == 0) { "sigaction $signal failed" }
    try {
        block()
    } finally {
        sigaction(signal, previous.ptr, null)
    }
}

actual fun <T> withSignalBlocked(
    signal: Int,
    block: () -> T,
): T = memScoped {
    val blocked = alloc<sigset_t>()
    sigemptyset(blocked.ptr)
    sigaddset(blocked.ptr, signal)
    val previous = alloc<sigset_t>()
    check(pthread_sigmask(SIG_BLOCK, blocked.ptr, previous.ptr) == 0) { "pthread_sigmask failed" }
    try {
        val now = alloc<sigset_t>()
        pthread_sigmask(SIG_BLOCK, null, now.ptr)
        check(sigismember(now.ptr, signal) == 1) { "signal $signal is still unblocked on this thread" }
        block()
    } finally {
        pthread_sigmask(SIG_SETMASK, previous.ptr, null)
    }
}
