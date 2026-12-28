package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** Has a logger report its trouble as the first argument says, and prints how many reports onReport took. */
internal object LoggerReportProgram {
    private val taken = CopyOnWriteArrayList<LoggerReport>()
    private val logger = Logger().also { it.set(sinks = listOf(TestSink("other"))) }
    private val log = logger.tag("app")

    private fun Logger.set(sinks: List<LogSink>? = null, onReport: ((LoggerReport) -> Unit)? = null) = configure {
        LoggerConfig(sinks?.map { sink -> ConfiguredSink(sink, allLevels) } ?: it.sinks, onReport)
    }.assertSuccess()

    private fun fail(name: String) = LogSink(name) { _, _ -> Err(refused) }

    @JvmStatic
    fun main(args: Array<String>) {
        when (args.single()) {
            "takes" -> {
                val throws = LogSink("throws") { _, _ -> error("disk on fire") }
                logger.set(listOf(fail("disk"), throws)) { taken += it }
                log.i { "lost" }
                log.i { error("no message") }
            }
            "throws" -> {
                logger.set(listOf(fail("disk"))) { error("cannot tell") }
                log.i { "lost" }
            }
            "logs" -> {
                logger.set {
                    taken += it
                    log.i { error("again") }
                }
                log.i { error("first") }
            }
            "goes" -> {
                logger.set { taken += it }
                log.i { error("told") }
                logger.set()
                log.i { error("printed") }
            }
        }
        // The second waits for what the first one's writes had to report.
        repeat(2) { val _ = logger.flush(5.seconds) }
        println("took ${taken.size}")
        exitProcess(0)
    }
}

/** What a logger writes to standard error, with and without a [LoggerConfig.onReport]. */
class LoggerReportJvmTest {
    /** Each report on standard error, which starts at the margin and goes on indented, and then the last line. */
    private fun reportsOf(what: String): List<String> {
        val output = outputsOf(
            listOf(listOf(LoggerReportProgram::class.java.name, what)),
            heap = "128m",
            limit = 30.seconds,
        ).single() ?: DID_NOT_END
        // Without what a JVM itself says there of the options it got from its environment.
        return output.trimEnd().split(Regex("\n(?=\\S)")).filterNot { it.startsWith("Picked up ") }
    }

    @Test
    fun `what onReport takes does not go to standard error`() {
        assertEquals(listOf("took 3"), reportsOf("takes"))
    }

    @Test
    fun `when onReport throws both the report and its throw go to standard error`() {
        val printed = reportsOf("throws")

        assertEquals(3, printed.size, "$printed")
        assertEquals("kern.logger: sink \"disk\" failed: $refused", printed[0])
        assertTrue(printed[1].startsWith("kern.logger: onReport threw\n"), printed[1])
        assertContains(printed[1], "cannot tell")
    }

    @Test
    fun `what a log call of onReport causes goes to standard error and not back to it`() {
        val printed = reportsOf("logs")

        assertEquals(2, printed.size, "$printed")
        assertContains(printed[0], "again")
        assertEquals("took 1", printed[1])
    }

    @Test
    fun `without onReport the next failure goes to standard error again`() {
        val printed = reportsOf("goes")

        assertEquals(2, printed.size, "$printed")
        assertContains(printed[0], "printed")
        assertEquals("took 1", printed[1])
    }
}
