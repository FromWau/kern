package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.javaCommand
import com.fromwau.kern.test.support.runToEnd
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Overflows the stack of several threads, logging at every level on the way out, and prints where a call failed that a
 * log call made and did not catch.
 */
internal object FailedCallProgram {
    private const val THREADS = 40
    private const val STACK = 180_000L

    /** The one that catches whatever a log call fails with. */
    private const val CATCHING = "logOrCount"

    // Fields and nothing that takes a call, as this runs on the full stack too.
    @JvmField
    var kept = 0

    @JvmField
    val thrown = arrayOfNulls<Throwable>(1_000)

    @JvmField
    val log = Logger().also { logger ->
        val sink = LogSink("noop", capacity = 1_000_000) { _, _ -> Ok(Unit) }
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
    }.tag("app")

    @JvmField
    val message: () -> String = { "deep" }

    private fun recurse(): Int = try {
        recurse() + 1
    } catch (e: StackOverflowError) {
        try {
            log.e(e, message = message)
        } catch (escaped: StackOverflowError) {
            thrown[kept++] = escaped
        }
        throw e
    }

    @JvmStatic
    fun main(args: Array<String>) {
        repeat(3) { log.i { "loads the rest" } }
        repeat(THREADS) {
            val overflow = {
                try {
                    val _ = recurse()
                } catch (_: StackOverflowError) {
                }
            }
            val deep = Thread(null, overflow, "deep", STACK)
            deep.start()
            deep.join()
        }
        // A method that finds no room for itself is the first of its trace. Nothing can catch that for the log call.
        val inside = thrown.take(kept)
            .map { it!!.stackTrace }
            .filter { trace -> trace.drop(1).any { it.methodName == CATCHING } }
            .map { it.first() }
        println(if (kept == 0) "nothing overflowed" else "$FOUND${inside.distinct()}")
        exitProcess(0)
    }

    const val FOUND = "failed inside: "
}

class FailedCallOverflowJvmTest {
    // Interpreted, as a compiled log call has the calls it makes inlined.
    @Test
    fun `a log call that fails on a full stack makes no call it does not catch as it counts its entry`() {
        val run = runToEnd(javaCommand(FailedCallProgram::class, jvmArgs = listOf("-Xint")))

        assertEquals("${FailedCallProgram.FOUND}[]", run.output.lines().last { it.isNotBlank() })
    }
}
