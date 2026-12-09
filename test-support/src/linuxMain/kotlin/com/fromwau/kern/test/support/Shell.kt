@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.test.support

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.PATH_MAX
import platform.posix.fread
import platform.posix.pclose
import platform.posix.popen
import platform.posix.readlink
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** How a [runShell] script ended: its exit code, or minus the signal that ended it, and what it printed. */
public data class ShellExit(
    val code: Int,
    val output: String,
)

/**
 * Runs [script] in `/bin/sh` with what it prints on standard output read to its end, ended by `timeout` after
 * [limit]. Decoded once at the end, so a character split between two reads comes whole. The code is the shell's: a
 * script whose last command must show its own death by a signal runs it with `exec`.
 */
public fun runShell(
    script: String,
    limit: Duration = 60.seconds,
): ShellExit {
    // In seconds with a fraction: `timeout 0` would mean no limit at all.
    val seconds = limit.inWholeMilliseconds.coerceAtLeast(1) / 1000.0
    val bounded = "exec timeout --preserve-status -s KILL ${seconds}s /bin/sh -c ${script.shellQuoted()}"
    val shell = popen(bounded, "r") ?: return ShellExit(-1, "popen failed")
    val bytes = memScoped {
        val buffer = allocArray<ByteVar>(4096)
        val read = ArrayList<ByteArray>()
        while (true) {
            val count = fread(buffer, 1u, 4096u, shell).toInt()
            if (count <= 0) break
            read += buffer.readBytes(count)
        }
        read.fold(ByteArray(0)) { all, piece -> all + piece }
    }
    return ShellExit(exitCodeOf(pclose(shell)), bytes.decodeToString())
}

/** A `wait` status as a shell reports it: the exit code, or minus the signal that ended the process. */
public fun exitCodeOf(status: Int): Int {
    val signal = status and 0x7f
    return if (signal == 0) (status shr 8) and 0xff else -signal
}

/** The path of this test binary, to run it again in a process of its own. */
public fun thisTestBinary(): String = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    val length = readlink("/proc/self/exe", buffer, (PATH_MAX - 1).toULong()).toInt()
    check(length > 0) { "no path to this test binary" }
    buffer.readBytes(length).decodeToString()
}
