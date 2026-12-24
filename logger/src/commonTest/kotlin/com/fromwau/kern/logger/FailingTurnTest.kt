@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.test.runTest

/** One sink that a configure, flush or close fails at, as on a full heap or stack, keeps no other from its turn. */
class FailingTurnTest {
    private val steps =
        listOf(Logger.Step.MENDING, Logger.Step.REPLACING, Logger.Step.WAKING, Logger.Step.WOKEN)
    private val made = mutableListOf<Logger>()

    @AfterTest
    fun cleanup() = made.forEach {
        it.failAt = null
        it.workerDispatcher = { sinkDispatcher() }
        it.removeAll()
    }

    private fun newLogger() = testLogger().also { made += it }

    /** Has this logger fail the [turn]th time from now on that it gets to [step]. */
    private fun Logger.failAtTurn(step: Logger.Step, turn: Int) {
        val turns = atomic(0)
        failAt = { if (it == step && turns.incrementAndGet() == turn) error("full") }
    }

    private suspend fun Logger.addIdle(count: Int): List<InstalledSink> {
        val recorders = List(count) { Recorder("sink $it") }
        val installed = recorders.map { addOrFail(it) }
        tag("app").i { "one" }
        eventually { recorders.all { it.messages == listOf("one") } && installed.all { it.isAsleep } }
        return installed
    }

    @Test
    fun `every removed sink is closed though the logger fails at one of them`() = runTest {
        for (step in steps) {
            for (turn in 1..4) {
                val logger = newLogger()
                val removed = logger.addIdle(count = 3)
                logger.failAtTurn(step, turn)

                logger.configure { LoggerConfig(emptyList()) }.assertSuccess()

                eventually { removed.all { it.state.value == SinkState.Done.Closed } }
            }
        }
    }

    @Test
    fun `every removed sink is closed though a task for one of them cannot start`() = runTest {
        for (turn in 1..6) {
            val logger = newLogger()
            val removed = logger.addIdle(count = 3)
            val turns = atomic(0)
            logger.workerDispatcher = { if (turns.incrementAndGet() == turn) error("full") else sinkDispatcher() }

            logger.configure { LoggerConfig(emptyList()) }.assertSuccess()

            eventually { removed.all { it.state.value == SinkState.Done.Closed } }
        }
    }

    @Test
    fun `sinks removed while nothing can be woken are closed by the next flush`() = runTest {
        val logger = newLogger()
        val removed = logger.addIdle(count = 3)
        logger.workerDispatcher = { error("full") }
        logger.failAt = { if (it == Logger.Step.WAKING) error("full") }
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        logger.workerDispatcher = { sinkDispatcher() }
        logger.failAt = null

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())

        eventually { removed.all { it.state.value == SinkState.Done.Closed } }
    }

    @Test
    fun `an added sink whose worker cannot start takes the next entry`() = runTest {
        for (turn in 1..2) {
            val logger = newLogger()
            val turns = atomic(0)
            logger.workerDispatcher = { if (turns.incrementAndGet() == turn) error("full") else sinkDispatcher() }
            val recorders = List(2) { Recorder("sink $it") }

            logger.configure { LoggerConfig(recorders.map { ConfiguredSink(it, allLevels) }) }.assertSuccess()
            logger.tag("app").i { "one" }

            eventually { recorders.all { it.messages == listOf("one") } }
        }
    }

    @Test
    fun `a configure that fails before its config is in force changes nothing`() = runTest {
        for (turn in 1..2) {
            val logger = newLogger()
            val failing = Recorder("failing", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
            val draining = logger.addOrFail(failing)
            logger.tag("app").i { "one" }
            eventually { draining.health.value.failures == 1L && draining.isAsleep }
            val kept = Recorder("kept")
            logger.replaceWith(kept)
            assertEquals<SinkState>(SinkState.Draining, draining.state.value)
            val before = logger.config.value
            val sinksBefore = logger.sinks.value
            logger.failAtTurn(Logger.Step.CONFIGURING, turn)

            val quiet = SinkConfig(LogLevel.ERROR)
            val sinks = listOf(ConfiguredSink(kept, quiet), ConfiguredSink(failing), ConfiguredSink(Recorder("new")))
            assertFailsWith<IllegalStateException> { val _ = logger.configure { LoggerConfig(sinks) } }

            assertEquals(before, logger.config.value)
            assertEquals(sinksBefore, logger.sinks.value)
            assertEquals(allLevels, sinksBefore.single().config.value)
            logger.tag("app").i { "two" }
            eventually { "two" in kept.messages }
            assertEquals(listOf(draining), logger.draining.value)
            eventually { draining.state.value == SinkState.Done.Closed }
            logger.removeOrFail(kept)
            eventually { sinksBefore.single().state.value == SinkState.Done.Closed }
        }
    }

    @Test
    fun `a line logged in a configure that then fails reaches the sinks that stay`() = runTest {
        for (turn in 1..2) {
            val logger = newLogger()
            val stays = Recorder("stays")
            val _ = logger.addOrFail(stays)
            val turns = atomic(0)
            logger.failAt = {
                if (it == Logger.Step.CONFIGURING && turns.incrementAndGet() == turn) {
                    logger.tag("app").i { "meanwhile" }
                    error("full")
                }
            }

            assertFailsWith<IllegalStateException> {
                val _ = logger.configure { LoggerConfig(listOf(ConfiguredSink(Recorder("never")))) }
            }

            eventually { stays.messages == listOf("meanwhile") }
        }
    }

    @Test
    fun `a sink taken back stays though the logger fails right after`() = runTest {
        val logger = newLogger()
        val sink = Recorder("back", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "one" }
        eventually { installed.health.value.failures == 1L && installed.isAsleep }
        logger.removeOrFail(sink)
        logger.failAtTurn(Logger.Step.TAKEN_BACK, turn = 1)

        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
        val _ = logger.awaitFlushed(50.milliseconds)

        assertEquals(listOf(installed), logger.sinks.value)
        assertEquals<SinkState>(SinkState.Active, installed.state.value)
        assertEquals(emptyList(), logger.draining.value)
    }

    @Test
    fun `health says that a worker could not start until one has`() = runTest {
        val logger = newLogger()
        logger.workerDispatcher = { error("no thread") }
        val sink = Recorder("late")

        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "one" }

        val stuck = installed.health.value
        assertIs<Thrown>(assertIs<SinkError.Dropped>(stuck.lastError).error)
        assertNotNull(stuck.failingSince)
        logger.workerDispatcher = { sinkDispatcher() }
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("one"), sink.messages)
        assertEquals(SinkHealth(), installed.health.value)
    }

    @Test
    fun `a worker that starts at last leaves a later failure in health`() = runTest {
        val logger = newLogger()
        logger.workerDispatcher = { error("no thread") }
        val installed = logger.addOrFail(Recorder("refuses", SinkFailure.Drop(), failWith = { _, _ -> refused }))
        logger.tag("app").i { "one" }
        logger.workerDispatcher = { sinkDispatcher() }

        logger.tag("app").i { "two" }
        val _ = logger.flush()
        // On JS and Wasm the flush wrote before the worker first ran.
        eventually { installed.isAsleep && installed.health.value.failures > 0 }
        realDelay(50.milliseconds)

        assertEquals(refused, installed.health.value.lastError)
        assertNotNull(installed.health.value.failingSince)
    }

    @Test
    fun `a worker that starts at last leaves a streak of failures that is over as it is`() = runTest {
        val logger = newLogger()
        val isRefusing = atomic(true)
        val sink = Recorder(
            "recovers",
            SinkFailure.Drop(Duration.ZERO),
            failWith = { _, _ -> refused.takeIf { isRefusing.value } },
        )
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "one" }
        eventually { installed.health.value.failingSince != null && installed.isAsleep }
        isRefusing.value = false
        logger.workerDispatcher = { error("no thread") }
        logger.isMendDue.store(true)
        logger.tag("app").i { "two" }
        assertNotEquals(refused, installed.health.value.lastError)
        logger.workerDispatcher = { sinkDispatcher() }

        val _ = logger.flush()
        eventually { "two" in sink.messages && installed.isAsleep }
        realDelay(50.milliseconds)

        assertNull(installed.health.value.failingSince)
        assertEquals(refused, installed.health.value.lastError)
    }

    @Test
    fun `a close closes every sink though the logger fails at one of them`() = runTest {
        for (step in steps + Logger.Step.CLOSING) {
            for (turn in 1..3) {
                val logger = newLogger()
                val recorders = List(3) { Recorder("sink $it") }
                recorders.forEach { val _ = logger.addOrFail(it) }
                logger.tag("app").i { "one" }
                eventually { recorders.all { it.messages == listOf("one") } }
                logger.failAtTurn(step, turn)

                val failed = logger.close(200.milliseconds).errorOrNull()?.errors.orEmpty()

                val closed = recorders.count { it.closes > 0 }
                assertTrue(closed >= 2, "$step $turn closed $closed, $failed")
                assertTrue(failed.size <= 1, "$step $turn: $failed")
            }
        }
    }

    @Test
    fun `a flush with entries queued returns though the logger fails to hurry one sink`() = runTest {
        for (step in listOf(Logger.Step.MENDING, Logger.Step.REPLACING)) {
            for (turn in 1..3) {
                val logger = newLogger()
                val sinks = List(3) {
                    Recorder("sink $it", SinkFailure.Retry(10.minutes), failWith = { _, _ -> refused })
                }
                val installed = sinks.map { logger.addOrFail(it) }
                logger.tag("app").i { "one" }
                eventually { installed.all { it.health.value.failures == 1L && it.isAsleep } }
                logger.failAtTurn(step, turn)

                val _ = logger.awaitFlushed(200.milliseconds)

                assertEquals(listOf(1, 1, 1), installed.map { it.queued })
                assertTrue(sinks.count { it.attempts > 1 } >= 2, "$step, $turn: ${sinks.map { it.attempts }}")
            }
        }
    }

    @Test
    fun `a flush writes every other sink though the logger fails as it writes one`() = runTest {
        for (turn in 1..3) {
            val logger = newLogger()
            val recorders = List(3) { Recorder("sink $it") }
            recorders.forEach { val _ = logger.addOrFail(it) }
            logger.failAtTurn(Logger.Step.WRITING, turn)
            logger.tag("app").i { "one" }

            val _ = logger.flush()
            logger.tag("app").i { "two" }
            val _ = logger.flush()

            assertEquals(2, recorders.count { "one" in it.messages }, "$turn")
            eventually { recorders.all { "two" in it.messages } }
        }
    }
}
