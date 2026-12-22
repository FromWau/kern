package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.test.runTest

class TransformTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)
    private val log = logger.tag("app")

    private fun add(sink: LogSink, transform: (LogEntry) -> LogEntry?): InstalledSink {
        logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(sink, allLevels, transform)) }.assertSuccess()
        return logger.sinks.value.single { it.sink === sink }
    }

    @Test
    fun `a transform changes entries for its sink alone`() = runTest {
        val changed = Recorder("changed")
        val plain = Recorder("plain")
        val _ = add(changed) { it.copy(message = it.message.uppercase()) }
        val _ = logger.addOrFail(plain)

        log.i { "one" }
        log.i { "two" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("ONE", "TWO"), changed.messages)
        assertEquals(listOf("one", "two"), plain.messages)
    }

    @Test
    fun `an entry skipped by a transform is no loss and never reaches the sink`() = runTest {
        val sink = Recorder()
        val installed = add(sink) { entry -> entry.takeIf { it.message != "secret" } }

        log.i { "secret" }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(0, sink.attempts)
        log.i { "shown" }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("shown"), sink.messages)
        assertEquals(0, installed.health.value.dropped)
        assertEquals(0, installed.queued)
    }

    @Test
    fun `an entry whose transform throws is not sent but counted and reported once`() = runTest {
        val sink = Recorder("strict")
        val other = Recorder("other")
        val installed = add(sink) { if (it.message.startsWith("bad")) error("no rule for it") else it }
        val _ = logger.addOrFail(other)

        log.i { "bad one" }
        log.i { "bad two" }

        assertEquals(Err(FlushError.Lost(mapOf("strict" to 2L), emptyMap())), logger.awaitFlushed())
        assertEquals(2, installed.health.value.dropped)
        assertEquals(0, installed.health.value.failures)
        assertEquals(0, sink.attempts)
        log.i { "good" }
        logger.awaitFlushedWithReports()
        assertEquals("dropped 2 entries this sink did not take", sink.messages.first().substringBefore(", logged"))
        assertEquals("good", sink.messages.last())
        assertEquals(1, reports.count { "no rule for it" in it }, "$reports")
        val told = other.entries.single { it.tag == INTERNAL_TAG }
        assertEquals("no rule for it", told.throwable?.message)
        assertTrue("strict" in told.message, told.message)
    }

    @Test
    fun `an entry written again is the same object and transformed once`() = runTest {
        var calls = 0
        val seen = mutableListOf<LogEntry>()
        val sink = Recorder(
            onFailure = SinkFailure.Retry(Duration.ZERO),
            failWith = { attempt, _ -> refused.takeIf { attempt < 3 } },
            onWrite = { seen += it },
        )
        val _ = add(sink) { it.copy(message = "${it.message} ${++calls}") }

        log.i { "entry" }
        // One flush per failed write: a write failing under Retry ends the flush that waited for it.
        repeat(3) { val _ = logger.awaitFlushed() }

        assertEquals(listOf("entry 1"), sink.messages)
        assertEquals(3, seen.size)
        seen.forEach { assertSame(seen.first(), it) }
    }

    @Test
    fun `a failed batch loses only the entries the transform left in it`() = runTest {
        val sink = BatchRecorder(onFailure = SinkFailure.Drop(Duration.ZERO), failWith = { _, _ -> refused })
        val installed = add(sink) { entry ->
            when (entry.message) {
                "2" -> null
                "3" -> error("no rule for it")
                else -> entry.copy(message = "new ${entry.message}")
            }
        }

        (1..4).forEach { log.i { "$it" } }
        val flushed = logger.awaitFlushed()

        val givenUp = sink.givenUp.flatten().map { it.message }.filter { it.startsWith("new") }
        assertEquals(listOf("new 1", "new 4"), givenUp)
        assertEquals(3, installed.health.value.dropped)
        assertEquals(Err(FlushError.Lost(mapOf("batches" to 3L), emptyMap())), flushed)
    }

    @Test
    fun `an entry a transform logs goes to the other sinks alone`() = runTest {
        val sink = Recorder("own")
        val other = Recorder("other")
        val _ = add(sink) { entry -> entry.also { log.i { "about ${it.message}" } } }
        val _ = logger.addOrFail(other)

        log.i { "entry" }
        logger.awaitFlushedWithReports()

        assertEquals(listOf("entry"), sink.messages)
        assertEquals(setOf("entry", "about entry"), other.messages.toSet())
    }

    @Test
    fun `a new level keeps the transform and a new transform replaces it`() = runTest {
        val sink = Recorder()
        val installed = add(sink) { it.copy(message = "first ${it.message}") }

        logger.configureOrFail(sink) { it.copy(level = LogLevel.DEBUG) }
        log.d { "a" }
        val _ = logger.awaitFlushed()
        logger.configure { config ->
            config.copy(sinks = config.sinks.map { each -> each.copy(transform = { it.copy(message = "second") }) })
        }.assertSuccess()
        log.d { "b" }
        val _ = logger.awaitFlushed()
        logger.configure { config -> config.copy(sinks = config.sinks.map { it.copy(transform = null) }) }.assertSuccess()
        log.d { "c" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("first a", "second", "c"), sink.messages)
        assertSame(installed, logger.sinks.value.single())
    }

    @Test
    fun `the warning about dropped entries passes by the transform`() = runTest {
        val seen = mutableListOf<String>()
        val sink = Recorder(
            onFailure = SinkFailure.Drop(Duration.ZERO),
            failWith = { attempt, _ -> refused.takeIf { attempt == 1 } },
        )
        val _ = add(sink) { entry -> entry.also { seen += it.message } }

        log.i { "lost" }
        val _ = logger.awaitFlushed()
        log.i { "kept" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("lost", "kept"), seen)
        assertEquals(2, sink.messages.size, "${sink.messages}")
        assertTrue(sink.messages.first().startsWith("dropped 1 entry"))
    }
}
