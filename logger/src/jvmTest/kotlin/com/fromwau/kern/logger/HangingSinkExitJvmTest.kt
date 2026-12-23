package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** A program with a sink whose close never returns, ended as its first argument says. */
internal object HangingSinkProgram {
    private object NeverCloses : LogSink {
        override val name = "never closes"

        override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)

        override fun close(): EmptyResult<SinkError> {
            while (true) Thread.onSpinWait()
        }
    }

    private fun closeLogger() = println("closed: ${Log.close(300.milliseconds)}")

    @JvmStatic
    fun main(args: Array<String>) {
        Log.configure { LoggerConfig(listOf(ConfiguredSink(NeverCloses))) }.assertSuccess()
        Log.tag("app").i { "line" }
        when (args.single()) {
            "return" -> closeLogger()
            "exitProcess" -> {
                closeLogger()
                exitProcess(3)
            }
            "hook" -> Runtime.getRuntime().addShutdownHook(thread(start = false) { closeLogger() })
        }
    }
}

/** A sink that hangs keeps no program alive. */
class HangingSinkExitJvmTest {
    private fun assertEnds(ending: String, exitCode: Int) {
        val ended = runToEnd(javaCommand(HangingSinkProgram::class, ending))

        assertEquals(exitCode, ended.code, ended.output)
        assertContains(ended.output, "CloseError(errors={never closes=[TimedOut(pending=0: ")
    }

    @Test
    fun `a program whose main returns ends`() = assertEnds("return", exitCode = 0)

    @Test
    fun `a program that calls exitProcess ends`() = assertEnds("exitProcess", exitCode = 3)

    @Test
    fun `a program that closes the logger in a shutdown hook ends`() = assertEnds("hook", exitCode = 0)
}
