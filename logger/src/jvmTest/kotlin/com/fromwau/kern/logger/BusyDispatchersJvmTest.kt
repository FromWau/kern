package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/** The most threads `Dispatchers.IO` itself uses on a machine with fewer cores than that. */
private const val IO_THREADS = 64

/** While the app holds every thread of `Dispatchers.Default` in loops that never suspend, and of `Dispatchers.IO`. */
class BusyDispatchersJvmTest {
    private val logger = testLogger()
    private val stop = atomic(false)
    private val spinning = atomic(0)
    private val blocking = atomic(0)

    @AfterTest
    fun cleanup() {
        stop.value = true
        logger.removeAll()
    }

    private fun holdEveryThread() {
        val cores = maxOf(2, Runtime.getRuntime().availableProcessors())
        val io = maxOf(IO_THREADS, cores)
        repeat(cores) {
            CoroutineScope(Dispatchers.Default).launch {
                spinning.incrementAndGet()
                while (!stop.value) Thread.onSpinWait()
            }
        }
        repeat(io) {
            CoroutineScope(Dispatchers.IO).launch {
                blocking.incrementAndGet()
                while (!stop.value) Thread.sleep(5)
            }
        }
        assertTrue(
            becomesTrueHere {
                // Default now and then leaves a loop queued beside a parked thread, until another launch wakes it.
                val _ = CoroutineScope(Dispatchers.Default).launch {}
                spinning.value == cores && blocking.value == io
            },
            "Default runs ${spinning.value} of $cores loops, IO ${blocking.value} of $io",
        )
    }

    // `eventually` waits on Dispatchers.Default, which these tests hold.
    private fun becomesTrueHere(condition: () -> Boolean): Boolean {
        val deadline = TimeSource.Monotonic.markNow() + 10.seconds
        while (!condition()) {
            if (deadline.hasPassedNow()) return false
            Thread.sleep(20)
        }
        return true
    }

    @Test
    fun `removed sinks leave memory while the app holds every Default and IO thread`() {
        holdEveryThread()

        val removed = List(200) { index ->
            val sink = Recorder("sink $index")
            val _ = logger.addOrFail(sink)
            logger.tag("app").i { "entry" }
            logger.removeOrFail(sink)
            WeakReference(sink)
        }

        fun kept(): Int = removed.count { it.get() != null }
        val _ = becomesTrueHere {
            System.gc()
            kept() <= 1
        }
        // The last one may still be on the stack of a thread that let go of it.
        assertTrue(kept() <= 1, "${kept()} of ${removed.size} removed sinks are still in memory")
    }

    @Test
    fun `a removed sink whose write hangs is abandoned while the app holds every Default and IO thread`() {
        holdEveryThread()
        val release = atomic(false)
        val sink = Recorder("hung", onWrite = { while (!release.value) Thread.sleep(5) })
        val installed = logger.addOrFail(sink)
        logger.tag("app").i { "entry" }
        assertTrue(becomesTrueHere { sink.attempts == 1 }, "the write never started")

        logger.removeOrFail(sink)

        val abandoned = becomesTrueHere { installed.state.value == SinkState.Done.Abandoned }
        release.value = true
        assertTrue(abandoned, "still ${installed.state.value}")
    }

    @Test
    fun `awaitFlushed returns within its timeout while the app holds every Default and IO thread`() {
        val release = atomic(false)
        val installed = logger.addOrFail(Recorder("hung", onWrite = { while (!release.value) Thread.sleep(5) }))
        holdEveryThread()
        logger.tag("app").i { "entry" }

        // On a thread of its own: a flush that waits for a Default thread ends for no timeout around it either.
        val flushed = AtomicReference<Result<Flushed, FlushError>?>(null)
        val flushing = thread(isDaemon = true) {
            flushed.set(runBlocking { logger.awaitFlushed(300.milliseconds) })
        }
        flushing.join(5_000)
        release.value = true

        assertEquals(Ok(Flushed.StillQueued(mapOf(installed.name to Pending.TimedOut(1)))), flushed.get())
    }
}
