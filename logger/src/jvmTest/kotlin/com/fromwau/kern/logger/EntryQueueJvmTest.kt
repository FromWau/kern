package com.fromwau.kern.logger

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

class EntryQueueJvmTest {
    private val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean

    private fun entry(message: String) =
        LogEntry(Instant.fromEpochSeconds(1), "app", LogLevel.INFO, message)

    /** Runs [attempt] with each number below [TRIES] on a stack that is full or nearly so, and says which broke off. */
    private fun refusedOnFullStack(attempt: (Int) -> Unit): BooleanArray {
        val isRefused = BooleanArray(TRIES)
        val begun = IntArray(1)
        repeat(THREADS) {
            onFullStack(innermost = TRIES / THREADS) {
                val index = begun[0]
                if (index < TRIES) {
                    begun[0] = index + 1
                    try {
                        attempt(index)
                    } catch (_: StackOverflowError) {
                        isRefused[index] = true
                    }
                }
            }
        }
        return isRefused
    }

    @Test
    fun `a step on a full stack loses no entry and gives none out twice`() {
        QueueStep.entries.forEach { step ->
            // The first loads classes.
            TriedStep(step).apply { run() }.assertNoneLost("with room")
            val tries = Array(TRIES) { TriedStep(step) }
            val isRefused = refusedOnFullStack { tries[it].run() }

            assertTrue(isRefused.count { it } >= THREADS, "$step: ${isRefused.count { it }} broke off")
            assertTrue(isRefused.any { !it }, "every $step broke off")
            tries.forEachIndexed { index, tried -> tried.assertNoneLost("try $index broke off: ${isRefused[index]}") }
        }
    }

    /** What this thread allocates to take one entry of a full queue, with or without a call that waits for room. */
    private fun bytesToTake(hasCaller: Boolean): Long {
        val queue = EntryQueue(capacity = 2, DropPolicy.Wait(1.minutes))
        repeat(2) { val _ = queue.offer(entry("queued")) }
        if (hasCaller) assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        val before = threads.currentThreadAllocatedBytes
        val batch = queue.take(limit = 1)
        val allocated = threads.currentThreadAllocatedBytes - before
        assertEquals("queued", batch?.entries?.single()?.message)
        assertEquals(if (hasCaller) 2 else 1, queue.size - 1)
        return allocated
    }

    /** The JVM allocates on a thread for itself too, as when it loads classes, so one measurement may show more. */
    private fun leastOf(bytes: () -> Long): Long = List(20) { bytes() }.min()

    private fun bytesOf(block: () -> Any?): Long {
        val before = threads.currentThreadAllocatedBytes
        val result = block()
        val allocated = threads.currentThreadAllocatedBytes - before
        assertNotNull(result)
        return allocated
    }

    private fun bytesToTakeDropped(): Long {
        val queue = EntryQueue(capacity = 1, DropPolicy.Newest)
        repeat(2) { val _ = queue.offer(entry("same")) }
        var taken: Gap? = null
        val count = CountDropped { dropped, _ -> taken = dropped }
        return bytesOf {
            queue.takeDropped(count)
            taken
        }
    }

    // On a full heap it could fail once the count was gone, which health then never showed.
    @Test
    fun `taking what was dropped allocates nothing but the gap`() {
        val at = Instant.fromEpochSeconds(1)

        assertEquals(leastOf { bytesOf { Gap(1, at, at) } }, leastOf { bytesToTakeDropped() })
    }

    private fun bytesToLeaveLine(): Long {
        val queue = EntryQueue(capacity = 2, DropPolicy.Wait(1.minutes))
        repeat(2) { val _ = queue.offer(entry("queued")) }
        val caller = assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        return bytesOf { queue.leaveLine(caller) }
    }

    // It is how a log call gives up its place on a full heap, and an object between the steps is a call between them.
    @Test
    fun `a call that leaves the line has an entry dropped without an allocation`() {
        assertEquals(0, leastOf { bytesToLeaveLine() })
    }

    // On a full heap it could fail there, with room free and the call still in line, so its thread's next went first.
    @Test
    fun `a call that waits is given its room without an allocation`() {
        assertEquals(leastOf { bytesToTake(hasCaller = false) }, leastOf { bytesToTake(hasCaller = true) })
    }

    /** A queue of one whose worker broke off once it had taken that one, before it gave the call in line its room. */
    private fun queueWithStranded(caller: (Offered.Waiting) -> Unit): EntryQueue {
        val queue = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes))
        val _ = queue.offer(entry("written"))
        caller(assertIs<Offered.Waiting>(queue.offer(entry("waits"))))
        // With nobody in line, as far as the worker sees.
        val inLine = queue.get("firstCaller")
        queue.set("firstCaller", null)
        queue.settle(assertNotNull(queue.take(limit = 1)))
        queue.set("firstCaller", inLine)
        return queue
    }

    private fun Any.declared(name: String) = javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun Any.get(field: String): Any? = declared(field).get(this)

    private fun Any.set(field: String, value: Any?) = declared(field).set(this, value)

    /** Leaves this queue of two as a worker does that breaks off with both counted as taken and still linked. */
    private fun EntryQueue.takeBothAndBreakOff() {
        val _ = EntryQueue::class.java.getDeclaredMethod("findOldest", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(this, 2)
        set("isUnlinking", true)
        set("waiting", 0)
    }

    private fun EntryQueue.takeMessage(): String? = take(limit = 1)?.also(::settle)?.entries?.single()?.message

    @Test
    fun `a call in line that a worker left without its room gets it from the next`() {
        val queue = queueWithStranded {}

        assertEquals("waits", queue.takeMessage())
    }

    @Test
    fun `a call in line that a worker left without its room gets it once its wait is over`() {
        var caller: Offered.Waiting? = null
        val queue = queueWithStranded { caller = it }

        val outcome = queue.leaveLine(caller!!)

        assertEquals(Offered.Outcome.Queued, outcome)
        assertEquals("waits", queue.takeMessage())
        assertEquals(0, queue.waitingCalls)
    }

    @Test
    fun `a worker that looks sees a call in line that the last one left without its room`() {
        assertNotNull(queueWithStranded {}.view.oldest)
    }

    @Test
    fun `a flush waits for a call in line that a worker left without its room`() {
        val queue = queueWithStranded {}

        assertEquals(false, queue.isSettled(queue.newest))
    }

    @Test
    fun `a call that leaves the line behind a take that broke off is not taken with it`() {
        val queue = EntryQueue(capacity = 2, DropPolicy.Wait(1.minutes))
        repeat(2) { val _ = queue.offer(entry("taken")) }
        val caller = assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        queue.takeBothAndBreakOff()

        val _ = queue.leaveLine(caller)

        assertEquals("waits", queue.takeMessage())
        assertEquals(0, queue.size)
    }

    @Test
    fun `calls in line get their room from the next step where one on a full stack breaks off`() {
        fun lineOfTwo() = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes)).also { queue ->
            val _ = queue.offer(entry("a"))
            listOf("b", "c").forEach { assertIs<Offered.Waiting>(queue.offer(entry(it))) }
        }

        fun EntryQueue.assertAllComeOut(tried: String) {
            val inHand = unsettledBatch?.also(::settle)?.entries.orEmpty().map { it.message }
            assertEquals(listOf("a", "b", "c"), inHand + generateSequence { takeMessage() }.toList(), tried)
            assertEquals(0, waitingCalls, tried)
        }
        // The first loads classes.
        lineOfTwo().apply { val _ = take(limit = 1) }.assertAllComeOut("with room")
        val queues = Array(TRIES) { lineOfTwo() }

        val isRefused = refusedOnFullStack { val _ = queues[it].take(limit = 1) }

        assertTrue(isRefused.any { it } && isRefused.any { !it }, "${isRefused.count { it }} broke off")
        queues.forEachIndexed { index, queue -> queue.assertAllComeOut("try $index broke off: ${isRefused[index]}") }
    }

    @Test
    fun `calls that leave from the middle and the end of the line keep the order of the rest`() {
        val queue = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes))
        val _ = queue.offer(entry("queued"))
        val inLine = listOf("a", "b", "c").map { assertIs<Offered.Waiting>(queue.offer(entry(it))) }

        val _ = queue.leaveLine(inLine[1])
        val _ = queue.leaveLine(inLine[2])
        assertIs<Offered.Waiting>(queue.offer(entry("d")))

        assertEquals(2, queue.waitingCalls)
        assertEquals(listOf("c", "a", "d"), generateSequence { queue.takeMessage() }.toList())
        assertEquals(0, queue.waitingCalls)
    }

    @Test
    fun `a call whose entry got the last place as the step broke off leaves the line with the next step`() {
        val queue = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes))
        val _ = queue.offer(entry("written"))
        val caller = assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        assertEquals("written", queue.takeMessage())
        caller.set("outcome", null)
        queue.set("firstCaller", caller)
        queue.set("lastCaller", caller)

        assertNotNull(queue.view.oldest)

        assertEquals(Offered.Outcome.Queued, caller.outcome)
        assertEquals(0, queue.waitingCalls)
        assertEquals("waits", queue.takeMessage())
        assertNull(queue.takeMessage())
    }

    @Test
    fun `a call still in line after it was told its outcome keeps that`() {
        val queue = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes))
        val _ = queue.offer(entry("queued"))
        val caller = assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        assertEquals(Offered.Outcome.DroppedFirst, queue.leaveLine(caller))
        queue.set("firstCaller", caller)
        queue.set("lastCaller", caller)

        assertEquals(Offered.Outcome.DroppedFirst, queue.awaitRoom(caller, TimeSource.Monotonic.markNow()))
        assertEquals(0, queue.waitingCalls)
    }

    /** A thread that is never woken, as where a step broke off before it got to that. */
    private class NeverWoken(private val thread: ParkableThread) : ParkableThread by thread {
        override fun unpark() = Unit
    }

    @Test
    fun `a call in line whose wake was lost goes on long before its time is over`() {
        val queue = EntryQueue(capacity = 1, DropPolicy.Wait(1.minutes))
        val _ = queue.offer(entry("written"))
        val outcome = AtomicReference<Offered.Outcome?>(null)
        val waits = thread(isDaemon = true) {
            val caller = queue.offer(entry("waits")) as Offered.Waiting
            caller.set("thread", NeverWoken(caller.thread))
            outcome.set(queue.awaitRoom(caller, TimeSource.Monotonic.markNow()))
        }
        val begun = TimeSource.Monotonic.markNow()
        while (waits.state != Thread.State.TIMED_WAITING && begun.elapsedNow() < 20.seconds) Thread.sleep(1)

        assertEquals("written", queue.takeMessage())
        waits.join(20_000)

        assertEquals(Offered.Outcome.Queued, outcome.get())
    }

    private companion object {
        const val THREADS = 20
        const val TRIES = THREADS * 100
    }
}
