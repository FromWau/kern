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

    // On a full heap it could fail there, with room free and the call still in line, so its thread's next went first.
    @Test
    fun `a call that waits is given its room without an allocation`() {
        assertEquals(leastOf { bytesToTake(hasCaller = false) }, leastOf { bytesToTake(hasCaller = true) })
    }

    private companion object {
        const val THREADS = 20
        const val TRIES = THREADS * 100
    }
}
