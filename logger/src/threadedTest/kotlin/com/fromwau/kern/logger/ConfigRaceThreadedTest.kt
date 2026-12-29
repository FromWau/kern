package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlin.time.measureTime
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest

/** A change of the config beside a flush, a close or a collector. */
class ConfigRaceThreadedTest {
    private val logger = testLogger(retireTimeout = 20.seconds)
    private val log = logger.tag("app")
    private val app = CoroutineScope(Dispatchers.IO)
    private val mayWrite = Gate()

    @AfterTest
    fun cleanup() {
        mayWrite.open()
        logger.removeAll()
        app.cancel()
    }

    /** Keeps the removed sinks, each with threads of its own, from growing too many. */
    private fun pause() = Gate().await(1.milliseconds)

    @Test
    fun `a close beside changes of the config is Ok for sinks that wrote everything`() = runTest {
        val end = TimeSource.Monotonic.markNow() + 2.seconds
        val changing = app.launch {
            while (end.hasNotPassedNow()) {
                val sink = Recorder("changing")
                val _ = logger.addOrFail(sink)
                logger.removeOrFail(sink)
                pause()
            }
        }
        val _ = logger.addOrFail(Recorder("kept"))
        val answers = mutableSetOf<EmptyResult<CloseError>>()
        var longest = Duration.ZERO

        while (end.hasNotPassedNow()) {
            longest = maxOf(longest, measureTime { answers += logger.close(10.seconds) })
        }
        changing.join()

        assertEquals(setOf<EmptyResult<CloseError>>(Ok(Unit)), answers)
        assertTrue(longest < 5.seconds, "a close took $longest")
    }

    @Test
    fun `a caller that goes on in place after its flush may flush and close`() = runTest {
        val sink = Recorder("slow", onWrite = { mayWrite.await(20.seconds) })
        val _ = logger.addOrFail(sink)
        log.i { "one" }
        eventually { sink.attempts == 1 }
        val answers = atomic(emptyList<Result<Any, ResultError>>())
        val _ = app.launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            val first = logger.awaitFlushed(20.seconds)
            log.i { "two" }
            val flushed = logger.flush(5.seconds)
            log.i { "three" }
            val closed = logger.close(5.seconds)
            answers.update { listOf(first, flushed, closed) }
        }

        mayWrite.open()

        eventually(20.seconds) { answers.value.isNotEmpty() }
        assertEquals(
            listOf<Result<Any, ResultError>>(Ok(Flushed.FullyWritten), Ok(Flushed.FullyWritten), Ok(Unit)),
            answers.value,
        )
        assertEquals(listOf("one", "two", "three"), sink.messages)
    }

    @Test
    fun `a collector that starts as its sink is removed holds up no change of the config`() = runTest {
        val slowest = atomic(Duration.ZERO)
        val end = TimeSource.Monotonic.markNow() + 3.seconds
        val installed = atomic<InstalledSink?>(null)
        val collecting = List(2) {
            app.launch {
                while (end.hasNotPassedNow()) {
                    val sink = installed.getAndSet(null) ?: continue
                    val _ = app.launch(Dispatchers.Unconfined) {
                        sink.state.collect { if (it != SinkState.Active) Gate().await(300.milliseconds) }
                    }
                }
            }
        }

        while (end.hasNotPassedNow()) {
            val sink = Recorder("collected")
            installed.value = logger.addOrFail(sink)
            val took = measureTime { logger.removeOrFail(sink) }
            slowest.update { maxOf(it, took) }
            pause()
        }
        collecting.forEach { it.join() }

        assertTrue(slowest.value < 250.milliseconds, "a change took ${slowest.value}")
    }

    @Test
    fun `a hanging sink is let go of in time though a close begins its watch as the sink is removed`() = runTest {
        val turns = List(2) { Turn() }
        val asked = atomic(0)
        val isRacing = atomic(false)
        val sink = Recorder("hangs", onWrite = { mayWrite.await(20.seconds) })
        val test = RunnerUnderTest(
            sink,
            dispatchers = {
                // The first two tasks from here on are the watch of the close and the word of the removal.
                if (isRacing.value) turns.getOrNull(asked.getAndIncrement())?.take()
                sinkDispatcher()
            },
        )
        test.log("one")
        eventually { sink.attempts == 1 }
        isRacing.value = true

        val closing = app.launch { val _ = test.runner.close(within(20.seconds)) }
        eventually { turns[0].hasCome.isOpen }
        val removing = app.launch { test.remove(moment) }
        eventually { turns[1].hasCome.isOpen }
        turns[0].mayGoOn.open()
        closing.join()
        turns[1].mayGoOn.open()
        removing.join()

        eventually { test.runner.isDead }
        assertEquals(SinkState.Done.Abandoned, test.runner.stateNow)
    }

    /** One thread that stands still where it was told to until it may go on. */
    private class Turn {
        val hasCome = Gate()
        val mayGoOn = Gate()

        fun take() {
            hasCome.open()
            mayGoOn.await()
        }
    }

    @Test
    fun `a config that a log call never left ends though the change removed no sink`() = runTest {
        val _ = logger.addOrFail(Recorder("kept"))
        val left = logger.inForce
        // As a log call does whose stack is too full to leave.
        left.enter()

        logger.configureOrFail(logger.sinks.value.single().sink) { SinkConfig(LogLevel.ERROR) }

        eventually(25.seconds) { left.ended.isCompleted }
    }
}
