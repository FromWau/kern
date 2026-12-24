package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.test.runTest

/** What an app's [LoggerConfig.onReport] gets, and what still goes to standard error. */
class LoggerReportTest {
    private val lock = reentrantLock()
    private val taken = mutableListOf<LoggerReport>()
    private val lines = mutableListOf<String>()
    private val logger = Logger().also { logger ->
        logger.reportFailuresTo { line -> lock.withLock { lines += line } }
        logger.removeAll()
    }
    private val log = logger.tag("app")

    private val reports: List<LoggerReport>
        get() = lock.withLock { taken.toList() }

    private val standardError: List<String>
        get() = lock.withLock { lines.toList() }

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun onReport(handler: (LoggerReport) -> Unit) =
        logger.configure { it.copy(onReport = handler) }.assertSuccess()

    private fun takeReports() = onReport { report -> lock.withLock { taken += report } }

    @Test
    fun `a sink that fails is reported to the app and not on standard error`() = runTest {
        takeReports()
        val _ = logger.addOrFail(LogSink("disk", SinkFailure.Drop(Duration.ZERO)) { _, _ -> Err(refused) })

        repeat(3) { log.i { "lost" } }
        val _ = logger.awaitFlushed()

        val line = "kern.logger: sink \"disk\" failed: $refused"
        assertEquals<List<LoggerReport>>(listOf(LoggerReport.SinkFailed("disk", refused, line)), reports)
        assertEquals(emptyList(), standardError)
    }

    @Test
    fun `a sink that throws is reported with what it threw and the other sinks still get the entry about it`() = runTest {
        takeReports()
        val thrown = IllegalStateException("disk on fire")
        val other = TestSink("other")
        val _ = logger.addOrFail(other)
        val _ = logger.addOrFail(LogSink("throws") { _, _ -> throw thrown })

        log.i { "lost" }
        val _ = logger.awaitFlushed()
        val _ = logger.awaitFlushed()

        val report = assertIs<LoggerReport.SinkFailed>(reports.single())
        assertEquals("throws", report.sink)
        assertEquals<SinkError>(SinkError.Dropped(Thrown(thrown)), report.error)
        assertContains(report.text, "disk on fire")
        assertSame(thrown, other.received.single { it.tag == INTERNAL_TAG }.throwable)
        assertEquals(emptyList(), standardError)
    }

    @Test
    fun `a sink that rejects entries is reported with its error`() = runTest {
        takeReports()
        val rejected = SinkError.Rejected(Thrown(IllegalStateException("too large")))
        val _ = logger.addOrFail(LogSink("remote") { _, _ -> Err(rejected) })

        log.i { "lost" }
        val _ = logger.awaitFlushed()

        assertEquals<SinkError>(rejected, assertIs<LoggerReport.SinkFailed>(reports.single()).error)
    }

    @Test
    fun `entries lost to a full queue are reported once with the size of the queue`() = runTest {
        takeReports()
        val isOpen = atomic(false)
        val retry = SinkFailure.Retry(backoff = 2.milliseconds)
        val sink = Recorder("narrow", retry, capacity = 2, failWith = { _, _ -> refused.takeUnless { isOpen.value } })
        val _ = logger.addOrFail(sink)

        repeat(10) { log.i { "entry $it" } }
        eventually { reports.any { it is LoggerReport.EntriesLost } }
        isOpen.value = true
        val _ = logger.awaitFlushed()

        val report = reports.filterIsInstance<LoggerReport.EntriesLost>().single()
        assertEquals("narrow", report.sink)
        assertEquals<LoggerReport.Loss>(LoggerReport.Loss.QueueFull(2), report.loss)
        assertEquals("kern.logger: sink \"narrow\" drops entries: its queue of 2 is full", report.text)
        assertEquals(emptyList(), standardError)
    }

    @Test
    fun `a message block that throws is reported for no sink`() {
        takeReports()
        val _ = logger.addOrFail(TestSink("other"))
        val thrown = IllegalStateException("no message")

        log.i { throw thrown }

        val report = assertIs<LoggerReport.Threw>(reports.single())
        assertNull(report.sink)
        assertSame(thrown, report.throwable)
        assertEquals(emptyList(), standardError)
    }

    @Test
    fun `a transform that throws is reported for its sink`() = runTest {
        takeReports()
        val thrown = IllegalStateException("cannot mask")
        val _ = logger.addOrFail(TestSink("masked"), transform = { throw thrown })

        log.i { "secret" }
        val _ = logger.awaitFlushed()

        val report = assertIs<LoggerReport.Threw>(reports.single())
        assertEquals("masked", report.sink)
        assertSame(thrown, report.throwable)
    }

    @Test
    fun `when onReport throws both the report and its throw go to standard error`() = runTest {
        onReport { error("cannot tell") }
        val _ = logger.addOrFail(LogSink("disk") { _, _ -> Err(refused) })

        log.i { "lost" }
        val _ = logger.awaitFlushed()

        eventually { standardError.size == 2 }
        assertEquals("kern.logger: sink \"disk\" failed: $refused", standardError[0])
        assertTrue(standardError[1].startsWith("kern.logger: onReport threw\n"), standardError[1])
        assertContains(standardError[1], "cannot tell")
    }

    @Test
    fun `what a log call of onReport causes goes to standard error and not back to it`() {
        val calls = atomic(0)
        onReport {
            calls.incrementAndGet()
            log.i { error("again") }
        }
        val _ = logger.addOrFail(TestSink("other"))

        log.i { error("first") }

        assertEquals(1, calls.value)
        assertContains(standardError.single(), "again")
    }

    @Test
    fun `without onReport the next failure goes to standard error again`() {
        takeReports()
        val _ = logger.addOrFail(TestSink("other"))
        log.i { error("told") }
        logger.configure { it.copy(onReport = null) }.assertSuccess()

        log.i { error("printed") }

        assertContains(reports.single().text, "told")
        assertContains(standardError.single(), "printed")
    }
}
