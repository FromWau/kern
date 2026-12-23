package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

class DropPolicyTest {
    private val logger = testLogger()
    private val log = logger.tag("app")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** A sink with room for [capacity] entries behind "first", which it fails to write until [open] is called. */
    private suspend fun heldSink(
        capacity: Int,
        drop: DropPolicy,
    ): HeldSink {
        val open = atomic(false)
        val sink = Recorder(
            onFailure = SinkFailure.Retry(backoff = 5.milliseconds),
            capacity = capacity,
            drop = drop,
            failWith = { _, _ -> refused.takeUnless { open.value } },
        )
        val installed = logger.addOrFail(sink)
        log.wtf { "first" }
        eventually { sink.attempts >= 1 }
        return HeldSink(sink, installed) { open.value = true }
    }

    private data class HeldSink(val sink: Recorder, val installed: InstalledSink, val open: () -> Unit)

    /** Opens the sink and returns what it then wrote after "first", the logger's own warnings aside. */
    private suspend fun HeldSink.written(): List<String> {
        open()
        val _ = logger.awaitFlushed()
        return sink.entries.filter { it.tag != INTERNAL_TAG }.map { it.message }.drop(1)
    }

    @Test
    fun `under LeastSevere the oldest of the least severe entries gives way and the rest keep their order`() = runTest {
        val held = heldSink(capacity = 4, DropPolicy.LeastSevere)

        log.i { "info 1" }
        log.e { "error 1" }
        log.d { "debug" }
        log.i { "info 2" }
        log.i { "info 3" }
        log.w { "warning" }
        log.e { "error 2" }

        assertEquals(3L, held.installed.health.value.dropped)
        assertEquals(listOf("error 1", "info 3", "warning", "error 2"), held.written())
    }

    @Test
    fun `under LeastSevere an arriving entry less severe than every waiting one is dropped`() = runTest {
        val held = heldSink(capacity = 2, DropPolicy.LeastSevere)

        log.w { "warning" }
        log.e { "error" }
        log.i { "info" }

        assertEquals(listOf("warning", "error"), held.written())
    }

    @Test
    fun `under Oldest and Newest the level of an entry does not matter`() = runTest {
        val oldest = heldSink(capacity = 2, DropPolicy.Oldest)
        log.e { "error" }
        log.w { "warning" }
        log.i { "info" }
        assertEquals(listOf("warning", "info"), oldest.written())
        logger.removeOrFail(oldest.sink)

        val newest = heldSink(capacity = 2, DropPolicy.Newest)
        log.i { "info" }
        log.w { "warning" }
        log.e { "error" }
        assertEquals(listOf("info", "warning"), newest.written())
    }

    @Test
    fun `every sink is LeastSevere unless told otherwise`() {
        val own = object : LogSink {
            override val name = "own"

            override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = Ok(Unit)
        }

        val drops = listOf(own, LogSink("lambda") { _, _ -> Ok(Unit) }, PlatformSink()).map { it.drop }

        assertEquals(List(3) { DropPolicy.LeastSevere }, drops)
    }

    @Test
    fun `configure refuses a wait that is negative or has no end`() {
        val before = logger.config.value

        listOf(-1.milliseconds, Duration.INFINITE).forEach { max ->
            val refusedSink = ConfiguredSink(Recorder("waiting", drop = DropPolicy.Wait(max)))
            val result = logger.configure { it.copy(sinks = it.sinks + refusedSink) }

            assertEquals("waiting", assertIs<ConfigError.Invalid>(assertIs<Err<ConfigError>>(result).error).name)
        }
        assertEquals(before, logger.config.value)
    }

    @Test
    fun `Wait of zero drops as LeastSevere does`() = runTest {
        val held = heldSink(capacity = 2, DropPolicy.Wait(Duration.ZERO))

        log.e { "error 1" }
        log.i { "info" }
        log.e { "error 2" }

        assertEquals(listOf("error 1", "error 2"), held.written())
    }

    @Test
    fun `the replay of a hold does not wait for room`() = runTest {
        val held = heldSink(capacity = 1, DropPolicy.Wait(20.seconds))
        logger.holdUntilConfigured()
        repeat(3) { log.i { "held $it" } }

        val took = TimeSource.Monotonic.measureTime { val _ = logger.awaitFlushed(Duration.ZERO) }

        assertTrue(took < 5.seconds, "the replay waited $took")
        assertEquals(listOf("held 2"), held.written())
    }
}
