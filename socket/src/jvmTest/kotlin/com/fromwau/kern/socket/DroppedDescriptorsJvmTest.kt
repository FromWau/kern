package com.fromwau.kern.socket

import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DroppedDescriptorsJvmTest {
    @Test
    fun `descriptors the system closes on receive at the descriptor limit fail the read`() {
        // A child of its own, as the limit is the whole process's; the JVM raises a soft limit, so both are set.
        val java = javaCommand(ReportDroppedDescriptors::class, jvmArgs = listOf("--enable-native-access=ALL-UNNAMED"))
        val ended = runToEnd(listOf("/bin/sh", "-c", "ulimit -n 512 && exec \"$@\"", "sh") + java)

        assertEquals(0, ended.code, ended.output)
        assertTrue(ended.output.lines().any { it == DROPPED_REPORT }, ended.output)
    }
}

/** Prints [droppedDescriptorsReport]. */
object ReportDroppedDescriptors {
    @JvmStatic
    fun main(args: Array<String>) {
        println(runBlocking { droppedDescriptorsReport() })
    }
}
