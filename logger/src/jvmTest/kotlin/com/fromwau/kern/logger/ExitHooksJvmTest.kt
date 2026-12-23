package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.concurrent.thread
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds

/** A program with the hooks of `docs/shutdown.md` and a sink too slow to write before the program ends by itself. */
internal object ExitHooksProgram {
    private fun installShutdownHook() {
        Runtime.getRuntime().addShutdownHook(
            thread(start = false) {
                Log.close().onError { failed -> System.err.println("log entries lost: ${failed.errors}") }
            },
        )
    }

    private fun installCrashHook() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, thrown ->
            Log.tag("App").wtf(thrown, "thread" to thread.name) { "uncaught exception" }
            Log.flush(2.seconds).onError { error -> System.err.println("log entries lost: $error") }
            if (previous != null) previous.uncaughtException(thread, thrown) else thrown.printStackTrace()
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val slow = LogSink("slow") { entry, _ ->
            Thread.sleep(300)
            println("written: ${entry.message} ${entry.fields}")
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(slow))) }.assertSuccess()
        when (args.single()) {
            "shutdown" -> {
                installShutdownHook()
                Log.tag("App").i { "last line" }
                exitProcess(0)
            }
            "crash" -> {
                installCrashHook()
                thread(name = "worker-1") { error("boom") }.join()
            }
        }
    }
}

/** The hooks `docs/shutdown.md` shows write what is queued when a program ends. */
class ExitHooksJvmTest {
    private fun outputOf(ending: String): String {
        val ended = runToEnd(javaCommand(ExitHooksProgram::class, ending))
        assertNotNull(ended.code, "the program did not end: ${ended.output}")
        return ended.output
    }

    @Test
    fun `the shutdown hook writes what is queued`() = assertContains(outputOf("shutdown"), "written: last line {}")

    @Test
    fun `the crash hook writes the exception before the trace is printed`() {
        val output = outputOf("crash")

        assertContains(output, "written: uncaught exception {thread=worker-1}")
        assertContains(output.substringAfter("written: "), "java.lang.IllegalStateException: boom")
    }
}
