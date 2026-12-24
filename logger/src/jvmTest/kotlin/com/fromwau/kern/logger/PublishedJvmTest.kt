package com.fromwau.kern.logger

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val ROUNDS = 20_000

class PublishedJvmTest {
    /** Refuses the first round started in it, and starts every later one without running it. */
    private class RefusingFirst : CoroutineScope {
        private val ended = Job().apply { cancel() }
        val rounds = AtomicInteger()

        override val coroutineContext: CoroutineContext
            get() = if (rounds.getAndIncrement() == 0) throw OutOfMemoryError("for a test") else ended
    }

    @Test
    fun `two changes at the same time after a round that could not start begin one round`() {
        val threads = Executors.newFixedThreadPool(2)
        try {
            repeat(ROUNDS) {
                val scope = RefusingFirst()
                val published = Published(0, scope)
                val _ = CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
                    published.collect {}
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
                assertEquals(2, scope.rounds.get(), "the round refused and one more")
            }
        } finally {
            threads.shutdownNow()
        }
    }
}
