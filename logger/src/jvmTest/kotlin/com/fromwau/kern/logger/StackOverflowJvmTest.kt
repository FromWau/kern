package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/** An app that runs into a real stack overflow inside a log call, catches it at the top and goes on. */
class StackOverflowJvmTest {
    /** Runs [call] at every depth until the stack of a thread of its own, about as small as [round] says, is full. */
    private fun overflow(round: Int, call: () -> Unit) {
        fun recurse(depth: Int): Int {
            call()
            return recurse(depth + 1) + 1
        }
        onSmallStack(round) {
            try {
                val _ = recurse(0)
            } catch (_: StackOverflowError) {
            }
        }
    }

    /** Runs [call] on a full stack, and again with one frame less on it each time, until it has room. */
    private fun untilItFits(round: Int, call: () -> Unit) {
        var isDone = false
        fun recurse() {
            try {
                recurse()
            } catch (_: StackOverflowError) {
                if (!isDone) {
                    call()
                    isDone = true
                }
            }
        }
        onSmallStack(round, ::recurse)
        assertTrue(isDone, "the call never had room in round $round")
    }

    private fun onSmallStack(round: Int, block: () -> Unit) {
        val deep = Thread(
            null,
            block,
            "deep",
            STACK + round * 97L,
        )
        deep.start()
        deep.join(10_000)
        assertTrue(!deep.isAlive, "the overflowing thread hangs in round $round")
    }

    private fun assertGoesOn(
        capacity: Int,
        drop: DropPolicy,
        config: SinkConfig = allLevels,
        bind: (TaggedLogger) -> TaggedLogger = { it },
        beforehand: (Logger) -> Unit = {},
    ) {
        repeat(ROUNDS) { round ->
            val logger = testLogger()
            val sink = Recorder(capacity = capacity, drop = drop)
            val installed = logger.addOrFail(sink, config)
            val log = bind(logger.tag("app"))
            beforehand(logger)

            overflow(round) { log.i { "deep" } }

            val logged = AtomicBoolean()
            val logging = thread(isDaemon = true) {
                log.e { "after" }
                logged.set(true)
            }
            logging.join(5_000)
            assertTrue(logged.get(), "a later log call hangs in round $round")
            val flushed = logger.flush(5.seconds)
            assertTrue("after" in sink.messages, "round $round: $flushed, $installed")
            logger.removeOrFail(sink)
            val done = runBlocking {
                withTimeoutOrNull(5.seconds) { installed.state.first { it is SinkState.Done } }
            }
            assertEquals<SinkState?>(SinkState.Done.Closed, done, "round $round")
        }
    }

    @Test
    fun `a sink goes on after the stack overflowed in a log call`() =
        assertGoesOn(capacity = 10_000, DropPolicy.LeastSevere)

    @Test
    fun `a sink goes on after the stack overflowed in a log call that waits for room`() =
        assertGoesOn(capacity = 4, DropPolicy.Wait(20.milliseconds))

    @Test
    fun `a sink goes on after the stack overflowed in a log call with bound fields and a level for its tag`() =
        assertGoesOn(
            capacity = 10_000,
            DropPolicy.LeastSevere,
            config = SinkConfig(LogLevel.ERROR, tags = mapOf("app" to LogLevel.DEBUG)),
            bind = { log -> log.fields { mapOf("user" to "ada") } },
        )

    @Test
    fun `a sink goes on after the stack overflowed during a hold`() =
        assertGoesOn(capacity = 10_000, DropPolicy.LeastSevere) { it.holdUntilConfigured() }

    @Test
    fun `a flush waiting goes on after the stack overflowed in a log call that dropped an entry`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        repeat(ROUNDS) { round ->
            val logger = testLogger()
            val written = CountDownLatch(1)
            val sink = Recorder(
                capacity = 4,
                drop = DropPolicy.Oldest,
                failWith = { _, _ ->
                    written.await()
                    null
                },
            )
            val installed = logger.addOrFail(sink)
            val log = logger.tag("app")
            log.i { "held up" }
            runBlocking {
                val flush = scope.async { logger.awaitFlushed(5.seconds) }
                eventually { installed.isWaitedFor }
                overflow(round) { log.i { "deep" } }
                written.countDown()

                assertNotNull(withTimeoutOrNull(4.seconds) { flush.await() }, "the flush of round $round hangs")
            }
            logger.removeAll()
        }
        scope.cancel()
    }

    @Test
    fun `a collector sees later values after the stack overflowed as one was set`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        repeat(ROUNDS) { round ->
            val published = Published(0, scope)
            val seen = AtomicInteger(-1)
            val collecting = scope.launch { published.collect { seen.set(it) } }
            eventually { seen.get() == 0 }

            untilItFits(round) { published.update { it + 1 } }
            published.value = -5

            eventually { seen.get() == -5 }
            collecting.cancel()
        }
        scope.cancel()
    }

    @Test
    fun `a launch with too little room fails before it starts anything`() = runBlocking {
        repeat(ROUNDS) { round ->
            val job = SupervisorJob()
            val failedStarts = AtomicInteger()
            val counting = CoroutineExceptionHandler { _, _ -> val _ = failedStarts.incrementAndGet() }
            val scope = CoroutineScope(job + counting)
            val runs = AtomicInteger()

            untilItFits(round) { val _ = scope.launchWithRoom { val _ = runs.incrementAndGet() } }

            eventually { job.children.none() }
            assertEquals(1, runs.get(), "runs in round $round")
            assertEquals(0, failedStarts.get(), "coroutines that failed to start in round $round")
        }
    }

    private companion object {
        const val STACK = 200_000L
        const val ROUNDS = 100
    }
}
