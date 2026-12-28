@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.thread
import kotlin.coroutines.CoroutineContext
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

/**
 * A program in which no delay and no timeout of a coroutine ends any more, as after a full heap ended the one thread
 * of the coroutine library that ends them. It waits for a sink whose write hangs.
 */
internal object DeadDelayProgram {
    /**
     * To be called before any coroutine: the library only starts a thread while it knows of none, and only a thread it
     * started makes it forget the one it has. So a dead one that comes first stays for good, while a live one goes on
     * ending delays, whatever stands in its place.
     */
    private fun endEveryDelay() {
        val dead = thread {}
        dead.join()
        val executor = Class.forName("kotlinx.coroutines.DefaultExecutor")
        val field = executor.getDeclaredField("_thread")
        field.isAccessible = true
        check(field.get(null) == null) { "a delay came first" }
        field.set(null, dead)
    }

    /** Removes a sink while a log call that never goes on is about to offer it an entry. */
    private fun endOfRemovedSink(): String {
        val isInside = CountDownLatch(1)
        val caller = AtomicReference<Thread?>(null)
        val terms = SinkTerms(
            retireTimeout = 200.milliseconds,
            dispatchers = {
                val behind = sinkDispatcher()
                object : CoroutineDispatcher() {
                    // Runs on the thread of the log call that wakes the first sink.
                    override fun dispatch(context: CoroutineContext, block: Runnable) {
                        if (Thread.currentThread() === caller.get()) {
                            isInside.countDown()
                            Thread.sleep(Long.MAX_VALUE)
                        }
                        behind.dispatch(context, block)
                    }
                }
            },
        )
        val sinks = listOf("first", "removed").map { name -> LogSink(name) { _, _ -> Ok(Unit) } }
        val logger = Logger()
        logger.configureOn(terms) { LoggerConfig(sinks.map { ConfiguredSink(it) }) }.assertSuccess()
        val _ = thread(isDaemon = true) {
            caller.set(Thread.currentThread())
            logger.tag("app").i { "never offered" }
        }
        isInside.await()
        val removed = logger.sinks.value.last()
        logger.configure { LoggerConfig(emptyList()) }.assertSuccess()
        val end = TimeSource.Monotonic.markNow() + 5.seconds
        while (removed.state.value != SinkState.Done.Closed && end.hasNotPassedNow()) Thread.sleep(10)
        return if (removed.state.value == SinkState.Done.Closed) "in time" else "$removed"
    }

    @JvmStatic
    fun main(args: Array<String>) {
        endEveryDelay()
        if (args.single() == "configure") return println(endOfRemovedSink()).also { exitProcess(0) }
        val hanging = SuspendingSink("hanging") { _, _ ->
            CompletableDeferred<Unit>().await()
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(hanging))) }.assertSuccess()
        val waiter = thread(isDaemon = true) { runBlocking(sinkDispatcher()) { delay(1.milliseconds) } }
        waiter.join(500)
        check(waiter.isAlive) { "delays still end" }
        Log.tag("app").i { "queued" }

        val timeout = 100.milliseconds
        val result: Any = when (args.single()) {
            "flush" -> Log.flush(timeout)
            "awaitFlushed" -> runBlocking { Log.awaitFlushed(timeout) }
            "close" -> Log.close(timeout)
            else -> runBlocking { Log.awaitClosed(timeout) }
        }
        println(if ("$result".contains(Regex("""TimedOut\(\w+=1\)"""))) "in time" else "$result")
        exitProcess(0)
    }
}

class DeadDelayJvmTest {
    @Test
    fun `a removed sink is closed though a log call never left and no delay ends`() {
        val program = listOf(DeadDelayProgram::class.java.name, "configure")

        // Without what the logger says there of the entry that the sink of the call lost.
        val output = outputsOf(listOf(program), heap = "256m", limit = 15.seconds, withStandardError = false).single()

        assertEquals("in time", output?.trimEnd()?.lines()?.last())
    }

    @Test
    fun `every flush and close returns by its timeout though no delay ends`() {
        val calls = listOf("flush", "awaitFlushed", "close", "awaitClosed")
        val programs = calls.map { listOf(DeadDelayProgram::class.java.name, it) }

        val ends = outputsOf(programs, heap = "256m", limit = 15.seconds).map { output ->
            output?.trimEnd()?.lines()?.last() ?: DID_NOT_END
        }

        assertEquals(calls.associateWith { "in time" }, calls.zip(ends).toMap())
    }
}
