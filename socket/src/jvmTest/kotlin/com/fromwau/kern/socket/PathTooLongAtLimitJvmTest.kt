package com.fromwau.kern.socket

import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PathTooLongAtLimitJvmTest {
    @Test
    fun `a path too long for a socket address is PathTooLong with no descriptor left to open`() {
        // A child of its own, as the limit is the whole process's; the JVM raises a soft limit, so both are set.
        val java = javaCommand(ReportPathTooLongAtLimit::class, jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"))
        val ended = runToEnd(listOf("/bin/sh", "-c", "ulimit -n 512 && exec \"$@\"", "sh") + java)

        assertEquals(0, ended.code, ended.output)
        assertTrue(ended.output.lines().any { it == PATH_TOO_LONG_AT_LIMIT_REPORT }, ended.output)
    }
}

/** Prints [pathTooLongAtLimitReport]. */
object ReportPathTooLongAtLimit {
    @JvmStatic
    fun main(args: Array<String>) {
        println(runBlocking { pathTooLongAtLimitReport() })
    }
}
