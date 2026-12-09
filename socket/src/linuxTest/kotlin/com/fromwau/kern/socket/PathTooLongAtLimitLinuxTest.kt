@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.socket

import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import com.fromwau.kern.test.support.thisTestBinary
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PathTooLongAtLimitLinuxTest {
    @Test
    fun `a path too long for a socket address is PathTooLong with no descriptor left to open`() {
        if (getenv(INNER) != null) return
        // A process of its own, as the limit is the whole process's.
        val exit = runShell(
            "ulimit -n 64 && $INNER=1 exec ${thisTestBinary().shellQuoted()} --ktest_filter='*PathTooLongAtLimitLinuxTest.inner*'",
            60.seconds,
        )

        assertEquals(0, exit.code, exit.output)
        assertTrue(exit.output.lines().any { it == PATH_TOO_LONG_AT_LIMIT_REPORT }, exit.output)
    }

    @Test
    fun `inner run at a low descriptor limit`() {
        if (getenv(INNER) == null) return
        println(runBlocking { pathTooLongAtLimitReport() })
    }

    private companion object {
        const val INNER = "KERN_SOCKET_TOO_LONG_AT_LIMIT"
    }
}
