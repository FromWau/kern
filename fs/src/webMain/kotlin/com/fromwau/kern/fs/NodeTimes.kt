@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import kotlin.time.Instant

/**
 * Sets the modification time of [path], a link followed, to [time]. Linux and macOS hosts on x64 or arm64 with
 * `node:ffi` do it with `utimensat`, exact to the nanosecond, leaving the access time. Elsewhere it is Node's `utimes`,
 * whose one double of seconds is exact to about 240 nanoseconds in this century and which sets the access time too; a
 * time kept so reads back unequal to the one set, and a mirror that compares modification times exactly copies again.
 */
internal fun setModifiedAt(
    path: Path,
    time: Instant,
) {
    val calls = timeCalls ?: return nodeCall(path) { nodeFs.utimesSync(path.toNodeBuffer(), time.asSeconds()) }
    val errno = calls.utimensat(path.toNodeBuffer(), time.epochSeconds.toDouble(), time.nanosecondsOfSecond)
    if (errno != 0) throw errnoFailure(path, errno)
}

/** [setModifiedAt] of the file open as [fd], which is [path]. */
internal fun setModifiedAt(
    fd: Int,
    path: Path,
    time: Instant,
) {
    val calls = timeCalls ?: return nodeCall(path) { nodeFs.futimesSync(fd, time.asSeconds()) }
    val errno = calls.futimens(fd, time.epochSeconds.toDouble(), time.nanosecondsOfSecond)
    if (errno != 0) throw errnoFailure(path, errno)
}

// Null where there is no exact call to make, which sends setModifiedAt to Node's utimes.
private val timeCalls: TimeCalls? get() = nodeLibcOrNull?.times
