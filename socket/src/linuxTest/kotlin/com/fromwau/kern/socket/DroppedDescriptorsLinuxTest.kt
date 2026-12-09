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

class DroppedDescriptorsLinuxTest {
    @Test
    fun `descriptors the system closes on receive at the descriptor limit fail the read`() {
        if (getenv(INNER) != null) return
        // A process of its own, as the limit is the whole process's.
        val exit = runShell(
            "ulimit -n 64 && $INNER=1 exec ${thisTestBinary().shellQuoted()} --ktest_filter='*DroppedDescriptorsLinuxTest.inner*'",
            60.seconds,
        )

        assertEquals(0, exit.code, exit.output)
        assertTrue(exit.output.lines().any { it == DROPPED_REPORT }, exit.output)
    }

    @Test
    fun `inner run at a low descriptor limit`() {
        if (getenv(INNER) == null) return
        println(runBlocking { droppedDescriptorsReport() })
    }

    private companion object {
        const val INNER = "KERN_SOCKET_LOW_FD_LIMIT"
    }
}
