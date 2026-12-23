package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

private const val EXIT_CODE = 3

/** A program that logs more than a pipe holds, closes the logger and ends, by `exitProcess` with a second argument. */
internal object StuckPipeProgram {
    @JvmStatic
    fun main(args: Array<String>) {
        val sink = if (args[0] == "stderr") StderrSink() else PlatformSink()
        Log.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        repeat(5_000) { Log.tag("app").i { "line $it with some text to fill the pipe" } }
        check(Log.close(300.milliseconds) is Err)
        if (args.size > 1) exitProcess(EXIT_CODE)
    }
}

class StuckPipeJvmTest {
    @Test
    fun `a console that nobody reads does not keep the program from ending after a close`() {
        val programs = listOf("stderr", "platform").flatMap { listOf(listOf(it) to 0, listOf(it, "exit") to EXIT_CODE) }
        for ((val arguments = first, val code = second) in programs) {
            // Both outputs are pipes to this process, which never reads them.
            val child = ProcessBuilder(javaCommand(StuckPipeProgram::class, *arguments.toTypedArray())).start()
            try {
                assertTrue(child.waitFor(30, TimeUnit.SECONDS), "$arguments did not end")
                assertEquals(code, child.exitValue(), "$arguments")
            } finally {
                val _ = child.destroyForcibly()
            }
        }
    }
}
