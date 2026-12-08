package com.fromwau.kern.fs

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString

/**
 * What [open] answers once nothing holds a lease on the file it opens. An open that may not wait fails with
 * EWOULDBLOCK where a plain open would wait for the lease holder to let go, so while [leased] says that is why, [open]
 * is made again after short pauses: until the holder lets go, or until Linux's `lease-break-time` and a margin have
 * passed, by which time the kernel has broken the lease itself. A pause cut short by a JVM interrupt stops it.
 */
internal fun <T> waitingOutLeases(
    leased: (T) -> Boolean,
    open: () -> T,
): T {
    var answer = open()
    if (!leased(answer)) return answer
    val giveUp = TimeSource.Monotonic.markNow() + leaseBreakTime() + LEASE_BREAK_MARGIN
    var pause = FIRST_LEASE_PAUSE
    while (giveUp.hasNotPassedNow()) {
        if (!sleepMillis(pause.inWholeMilliseconds)) return answer
        answer = open()
        if (!leased(answer)) return answer
        pause = minOf(pause * 2, LONGEST_LEASE_PAUSE)
    }
    return answer
}

/** How long Linux lets a lease holder take to let go, from `/proc/sys/fs/lease-break-time`; its default 45 s unread. */
private fun leaseBreakTime(): Duration = try {
    SystemFileSystem
        .source(Path("/proc/sys/fs/lease-break-time"))
        .buffered()
        .use { it.readString() }
        .trim()
        .toIntOrNull()
        ?.seconds
} catch (_: Exception) {
    null
} ?: DEFAULT_LEASE_BREAK_TIME

private val DEFAULT_LEASE_BREAK_TIME = 45.seconds

private val LEASE_BREAK_MARGIN: Duration = 1.seconds

private val FIRST_LEASE_PAUSE: Duration = 5.milliseconds

private val LONGEST_LEASE_PAUSE: Duration = 200.milliseconds
