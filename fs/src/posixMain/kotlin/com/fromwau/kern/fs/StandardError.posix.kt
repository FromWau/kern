@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.text.encodeUtf8
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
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

private val LONGEST_WAIT: Duration = 1.seconds

/**
 * Drops what is left of [text] once standard error has taken nothing for a second, as a full pipe that nobody reads:
 * no program is kept from ending by a warning. For the same reason it goes around C's `stderr`, whose lock `exit` waits
 * for.
 */
internal actual fun printToStandardError(text: String) {
    val bytes = "$text\n".encodeUtf8()
    var written = 0
    var giveUp = TimeSource.Monotonic.markNow() + LONGEST_WAIT
    while (written < bytes.size && takesMoreBefore(giveUp)) {
        val count = bytes.usePinned { pinned ->
            write(STDERR_FILENO, pinned.addressOf(written), minOf(PIECE, bytes.size - written).convert())
        }.convert<Int>()
        if (count < 0 && posix_errno() != EINTR) return
        if (count > 0) {
            written += count
            giveUp = TimeSource.Monotonic.markNow() + LONGEST_WAIT
        }
    }
}

/** Waits until standard error can be written, or an error of it shows by a write; false when [giveUp] came first. */
private fun takesMoreBefore(giveUp: TimeSource.Monotonic.ValueTimeMark): Boolean = memScoped {
    val asked = alloc<pollfd>()
    asked.fd = STDERR_FILENO
    asked.events = POLLOUT.convert()
    var ready: Int
    do {
        // A signal cuts the wait short, so each try waits only for what is left of it.
        val left = (-giveUp.elapsedNow()).coerceAtLeast(Duration.ZERO)
        ready = poll(asked.ptr, 1.convert(), left.inWholeMilliseconds.toInt())
    } while (ready < 0 && posix_errno() == EINTR && giveUp.hasNotPassedNow())
    ready > 0
}
