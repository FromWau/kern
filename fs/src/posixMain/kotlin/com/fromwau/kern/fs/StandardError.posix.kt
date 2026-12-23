@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import platform.posix.EINTR
import platform.posix.POLLOUT
import platform.posix.STDERR_FILENO
import platform.posix.poll
import platform.posix.pollfd
import platform.posix.posix_errno
import platform.posix.write

/** Each POSIX system takes this much without blocking once a pipe is ready to be written. */
private const val PIECE = 512

private const val WAIT_MILLIS = 1_000

/**
 * Drops what is left of [text] once standard error has taken nothing for a second, as a full pipe that nobody reads:
 * no program is kept from ending by a warning. For the same reason it goes around C's `stderr`, whose lock `exit` waits
 * for.
 */
internal actual fun printToStandardError(text: String) {
    val bytes = "$text\n".encodeToByteArray()
    var written = 0
    while (written < bytes.size && takesMore()) {
        val count = bytes.usePinned { pinned ->
            write(STDERR_FILENO, pinned.addressOf(written), minOf(PIECE, bytes.size - written).convert())
        }.convert<Int>()
        if (count < 0 && posix_errno() != EINTR) return
        written += count.coerceAtLeast(0)
    }
}

/** Waits until standard error can be written, or an error of it shows by a write; false when it took too long. */
private fun takesMore(): Boolean = memScoped {
    val asked = alloc<pollfd>()
    asked.fd = STDERR_FILENO
    asked.events = POLLOUT.convert()
    var ready: Int
    do {
        ready = poll(asked.ptr, 1.convert(), WAIT_MILLIS)
    } while (ready < 0 && posix_errno() == EINTR)
    ready > 0
}
