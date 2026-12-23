@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.shellQuoted
import com.fromwau.kern.test.support.thisTestBinary
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.dup2
import platform.posix.getenv
import platform.posix.pipe

private const val SINK_OF_CHILD = "KERN_STUCK_PIPE_CHILD"
private const val EXIT_CODE = 3

class StuckPipeLinuxTest {
    // In a process of its own, which starts no other: with the variable set it only logs and exits.
    @Test
    fun `a console that nobody reads does not keep the program from ending after a close`() {
        getenv(SINK_OF_CHILD)?.toKString()?.let { logIntoStuckPipe(it) }
        val program = "${thisTestBinary().shellQuoted()} --ktest_filter='*StuckPipeLinuxTest*'"
        for (sink in listOf("stderr", "platform")) {
            val exit = runShell("$SINK_OF_CHILD=$sink exec $program > /dev/null 2>&1", limit = 10.seconds)

            assertEquals(EXIT_CODE, exit.code, sink)
        }
    }

    private fun logIntoStuckPipe(name: String): Nothing {
        memScoped {
            // Its reading end stays open in this process, which never reads it.
            val ends = allocArray<IntVar>(2)
            check(pipe(ends) == 0)
            for (stream in 1..2) check(dup2(ends[1], stream) == stream)
        }
        val sink = if (name == "stderr") StderrSink() else PlatformSink()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        repeat(5_000) { Log.tag("app").i { "line $it with some text to fill the pipe" } }
        exitProcess(if (Log.close(300.milliseconds) is Err) EXIT_CODE else 0)
    }
}
