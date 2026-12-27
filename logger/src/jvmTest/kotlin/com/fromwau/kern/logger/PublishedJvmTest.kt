package com.fromwau.kern.logger

import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val ROUNDS = 20_000

class PublishedJvmTest {
    /** Refuses the first round started in it, and runs every later one. */
    private class RefusingFirst : CoroutineScope {
        private val rounds = AtomicInteger()

        override val coroutineContext: CoroutineContext
            get() = if (rounds.getAndIncrement() == 0) throw OutOfMemoryError("for a test") else EmptyCoroutineContext
    }

    @Test
    fun `collectors end at the newest of two changes at the same time after a round that could not start`() {
        val threads = Executors.newFixedThreadPool(2)
        try {
            repeat(ROUNDS) { round ->
                val published = Published(0, RefusingFirst())
                val seen = AtomicInteger(-1)
                val collecting = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    published.collect { seen.set(it) }
                }
                published.value = 1
                val ready = AtomicInteger()
                val changes = List(2) { change ->
                    threads.submit(
                        Callable {
                            val _ = ready.incrementAndGet()
                            // No barrier, which wakes one thread too long before the other for them to meet.
                            while (ready.get() < 2) Thread.onSpinWait()
                            published.value = 2 + change
                        },
                    )
                }
                changes.forEach { it.get() }
                val deadline = System.nanoTime() + 5.seconds.inWholeNanoseconds
                while (seen.get() != published.value && System.nanoTime() < deadline) Thread.onSpinWait()
                assertEquals(published.value, seen.get(), "in round $round")
                collecting.cancel()
            }
        } finally {
            threads.shutdownNow()
        }
    }

    @Test
    fun `changes start no task while a collector blocks the round under way`() {
        val started = AtomicInteger()
        val scope = object : CoroutineScope {
            override val coroutineContext: CoroutineContext
                get() = EmptyCoroutineContext.also { val _ = started.incrementAndGet() }
        }
        val published = Published(0, scope)
        val blocked = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val newest = CountDownLatch(1)
        val collecting = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            published.collect { value ->
                if (value == 1) {
                    blocked.countDown()
                    goOn.await()
                }
                if (value == 1_001) newest.countDown()
            }
        }
        published.value = 1
        assertTrue(blocked.await(10, TimeUnit.SECONDS), "the change was not collected")
        val before = started.get()

        repeat(1_000) { published.update { it + 1 } }

        assertEquals(before, started.get())
        goOn.countDown()
        assertTrue(newest.await(10, TimeUnit.SECONDS), "the newest value was not collected")
        collecting.cancel()
    }

    @Test
    fun `collectors see the next change after the stack overflowed in one`() {
        // Whether one overflow meets the wrong place is chance, which so many programs hardly all have.
        val programs = List(8) { listOf(PublishedOverflowProgram::class.java.name) }

        val outputs = outputsOf(programs, heap = "256m", limit = 60.seconds, withStandardError = false)

        assertEquals(List(programs.size) { "fine\n" }, outputs)
    }
}

/** Changes a collected value at every depth until the stack is full, then once more with room, with ever new stacks. */
internal object PublishedOverflowProgram {
    private const val ROUNDS = 20
    private const val NEXT = -1

    private fun changeUntilFull(published: Published<Int>): Int {
        published.update { it + 1 }
        return changeUntilFull(published) + 1
    }

    private fun isNextSeen(round: Int): Boolean {
        val scope = CoroutineScope(Dispatchers.Default)
        val published = Published(0, scope)
        val collecting = CountDownLatch(1)
        val next = CountDownLatch(1)
        val _ = scope.launch {
            published.collect { value ->
                collecting.countDown()
                if (value == NEXT) next.countDown()
            }
        }
        check(collecting.await(10, TimeUnit.SECONDS)) { "nothing collects" }
        val deep = Thread(
            null,
            {
                try {
                    val _ = changeUntilFull(published)
                } catch (_: StackOverflowError) {
                }
            },
            "deep",
            300_000L + round * 97L,
        )
        deep.start()
        deep.join(20_000)
        published.value = NEXT
        return next.await(2, TimeUnit.SECONDS).also { scope.cancel() }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val missed = (0 until ROUNDS).firstOrNull { !isNextSeen(it) }
        println(if (missed == null) "fine" else "a collector missed the change after overflow $missed")
        exitProcess(0)
    }
}
