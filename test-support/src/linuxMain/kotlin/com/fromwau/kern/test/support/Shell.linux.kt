@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.test.support

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.PATH_MAX
import platform.posix.readlink
import kotlin.time.Duration

internal actual fun limitCommand(limit: Duration): String {
    // In seconds with a fraction: `timeout 0` would mean no limit at all.
    val seconds = limit.inWholeMilliseconds.coerceAtLeast(1) / 1000.0
    return "timeout --preserve-status -s KILL ${seconds}s"
}

/** The path of this test binary, to run it again in a process of its own. */
public fun thisTestBinary(): String = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    val length = readlink("/proc/self/exe", buffer, (PATH_MAX - 1).toULong()).toInt()
    check(length > 0) { "no path to this test binary" }
    buffer.readBytes(length).decodeToString()
}
