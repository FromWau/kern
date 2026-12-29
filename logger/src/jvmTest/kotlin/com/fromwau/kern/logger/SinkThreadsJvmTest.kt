package com.fromwau.kern.logger

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** Dispatches on a full stack, and prints what the dispatchers did with their tasks after that. */
internal object FullStackDispatchProgram {
    internal class Tried(val dispatcher: CoroutineDispatcher) {
        val inside = AtomicInteger()
        val most = AtomicInteger()
        val ran = CountDownLatch(1)
        val done = CountDownLatch(1)

        /** Runs until the last, for long enough to meet another that runs beside it. */
        val task = Runnable {
            most.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
            val end = System.nanoTime() + 300_000_000
            // Not over sooner where it is interrupted, as every thread is below.
            while (System.nanoTime() < end) LockSupport.parkNanos(end - System.nanoTime()).also { Thread.interrupted() }
            inside.decrementAndGet()
            ran.countDown()
        }
    }

    private const val CALLS = 200

    /** How many full stacks follow each other at once: some 1000 threads at most, as macOS may allow a process 2048. */
    private val stacksAtOnce = listOf(2, 3, 4, 5)

    // Fields, as they are used where there is no room for more.
    @JvmField
    val dispatchers = List(stacksAtOnce.sum() * CALLS) { Tried(sinkDispatcher()) }.toTypedArray()

    @JvmField
    val overflows = arrayOfNulls<StackOverflowError>(dispatchers.size)

    @JvmField
    var next = 0

    /** Whether a dispatch began before it met the full stack, which else had no room for the call itself. */
    private fun StackOverflowError.isFromInside(): Boolean =
        stackTrace.drop(1).any { it.className == dispatchers[0].dispatcher.javaClass.name }

    private fun loggerThreads() = Thread.getAllStackTraces().keys.filter { it.name == "kern-logger" }

    @JvmField
    var last = 0

    private fun dispatchOnFullStack() {
        last = next + CALLS
        onFullStack(innermost = CALLS) {
            // It counts anew from a call that had no room to begin.
            if (next == last) return@onFullStack
            val tried = next++
            try {
                dispatchers[tried].dispatcher.dispatch(EmptyCoroutineContext, dispatchers[tried].task)
            } catch (e: StackOverflowError) {
                overflows[tried] = e
            }
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // The test shows the last line, which a stack trace would end with a frame.
        Thread.setDefaultUncaughtExceptionHandler { _, thrown -> println("threw $thrown") }
        // Threads that rest, for the dispatches to come.
        val warm = List(CALLS) { sinkDispatcher() }
        val warmed = CountDownLatch(warm.size)
        warm.forEach { it.dispatch(EmptyCoroutineContext) { warmed.countDown() } }
        warmed.await()
        Thread.sleep(200)

        var cutOff = 0
        var silent = 0
        var parallel = 0
        stacksAtOnce.forEach { stacks ->
            val first = next
            repeat(stacks) { dispatchOnFullStack() }
            val again = (first..<next).filter { overflows[it] != null }.map { dispatchers[it] }
            again.forEach { tried ->
                tried.dispatcher.dispatch(EmptyCoroutineContext, tried.task)
                tried.dispatcher.dispatch(EmptyCoroutineContext) { tried.done.countDown() }
            }
            // Has every thread look for work now that would else look later.
            loggerThreads().forEach { it.interrupt() }
            val end = System.nanoTime() + 10_000_000_000
            fun CountDownLatch.isOpenInTime() = await(end - System.nanoTime(), TimeUnit.NANOSECONDS)
            silent += again.count { !it.done.isOpenInTime() }
            silent += (first..<next).count { overflows[it] == null && !dispatchers[it].ran.isOpenInTime() }
            parallel += again.count { it.most.get() > 1 }
            cutOff += (first..<next).count { overflows[it]?.isFromInside() == true }
            // For the threads to rest again.
            Thread.sleep(100)
        }
        // One for each stack, half of the fewest seen: with none cut off inside, nothing was tested.
        val isFine = cutOff >= stacksAtOnce.sum() && silent + parallel == 0
        println(if (isFine) "fine" else "$silent silent and $parallel parallel, $cutOff cut off inside of $next")
        exitProcess(0)
    }
}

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

    @Test
    fun `a dispatcher whose dispatch met a full stack runs what comes later one at a time`() {
        // One after the other, as each has some 1000 threads.
        val outputs = List(3) {
            outputsOf(listOf(listOf(FullStackDispatchProgram::class.java.name)), "256m", 60.seconds).single()
        }

        assertEquals(List(3) { "fine" }, outputs.map { it?.trimEnd()?.lines()?.last() ?: DID_NOT_END })
    }
}
