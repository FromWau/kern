package com.fromwau.kern.logger

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** What runs a sink's worker: tasks one at a time and in order, on threads that keep no program running. */
class SinkThreadsJvmTest {
    private fun CoroutineDispatcher.run(task: () -> Unit) = dispatch(EmptyCoroutineContext, Runnable { task() })

    private fun CountDownLatch.awaitOpen() = assertTrue(await(10, TimeUnit.SECONDS), "not done in time")

    @Test
    fun `tasks from many threads run one at a time and those of one thread in order`() {
        val dispatcher = sinkDispatcher()
        val inside = AtomicInteger()
        val most = AtomicInteger()
        val ran = CopyOnWriteArrayList<Pair<Int, Int>>()
        val done = CountDownLatch(4 * 250)

        val threads = List(4) { thread ->
            Thread {
                repeat(250) { task ->
                    dispatcher.run {
                        most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                        ran += thread to task
                        inside.decrementAndGet()
                        done.countDown()
                    }
                }
            }
        }
        threads.forEach { it.start() }

        done.awaitOpen()
        assertEquals(1, most.get())
        val byThread = ran.groupBy({ it.first }, { it.second })
        assertEquals(List(4) { it }.associateWith { List(250) { task -> task } }, byThread.toSortedMap().toMap())
    }

    @Test
    fun `a task that throws takes no other with it`() {
        val dispatcher = sinkDispatcher()
        val done = CountDownLatch(1)

        dispatcher.run { throw OutOfMemoryError("for a test") }
        dispatcher.run { done.countDown() }

        done.awaitOpen()
    }

    @Test
    fun `a dispatcher whose thread blocks holds up no other and every thread is a daemon`() {
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        val threads = CopyOnWriteArrayList<Thread>()

        sinkDispatcher().run { release.await(10, TimeUnit.SECONDS) }
        sinkDispatcher().run {
            threads += Thread.currentThread()
            done.countDown()
        }

        done.awaitOpen()
        release.countDown()
        assertTrue(threads.single().isDaemon)
    }
}
