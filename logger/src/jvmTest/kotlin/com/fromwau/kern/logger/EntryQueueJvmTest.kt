package com.fromwau.kern.logger

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class EntryQueueJvmTest {
    private val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean

    private fun entry(message: String) =
        LogEntry(Instant.fromEpochSeconds(1), "app", LogLevel.INFO, message)

    @Test
    fun `a step on a full stack loses no entry and gives none out twice`() {
        QueueStep.entries.forEach { step ->
            // The first loads classes.
            TriedStep(step).apply { run() }.assertNoneLost("with room")
            val tries = Array(TRIES) { TriedStep(step) }
            val isRefused = BooleanArray(TRIES)
            val begun = IntArray(1)
            repeat(THREADS) {
                onFullStack(innermost = TRIES / THREADS) {
                    val index = begun[0]
                    if (index < TRIES) {
                        begun[0] = index + 1
                        try {
                            tries[index].run()
                        } catch (_: StackOverflowError) {
                            isRefused[index] = true
                        }
                    }
                }
            }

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
        @Suppress("UNCHECKED_CAST")
        val callers = EntryQueue::class.java.getDeclaredField("callers").apply { isAccessible = true }
            .get(queue) as ArrayDeque<Offered.Waiting>
        val inLine = callers.removeFirst()
        queue.settle(assertNotNull(queue.take(limit = 1)))
        callers.addLast(inLine)
        return queue
    }

    private fun EntryQueue.set(field: String, value: Any) =
        EntryQueue::class.java.getDeclaredField(field).apply { isAccessible = true }.set(this, value)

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

    private companion object {
        const val THREADS = 20
        const val TRIES = THREADS * 100
    }
}
