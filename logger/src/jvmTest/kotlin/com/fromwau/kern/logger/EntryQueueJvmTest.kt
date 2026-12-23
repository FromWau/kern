package com.fromwau.kern.logger

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class EntryQueueJvmTest {
    private val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean

    private fun entry(message: String) =
        LogEntry(Instant.fromEpochSeconds(1), "app", LogLevel.INFO, message)

    /** What this thread allocates to take one entry of a full queue, with or without a call that waits for room. */
    private fun bytesToTake(hasCaller: Boolean): Long {
        val queue = EntryQueue(capacity = 2, DropPolicy.Wait(1.minutes), onDropped = {})
        repeat(2) { val _ = queue.offer(entry("queued")) }
        if (hasCaller) assertIs<Offered.Waiting>(queue.offer(entry("waits")))
        val before = threads.currentThreadAllocatedBytes
        val batch = queue.take(limit = 1)
        val allocated = threads.currentThreadAllocatedBytes - before
        assertEquals("queued", batch?.entries?.single()?.message)
        assertEquals(if (hasCaller) 2 else 1, queue.size - 1)
        return allocated
    }

    // On a full heap it could fail there, with room free and the call still in line, so its thread's next went first.
    @Test
    fun `a call that waits is given its room without an allocation`() {
        // The first of each load classes.
        repeat(5) { val _ = listOf(true, false).map(::bytesToTake) }

        assertEquals(bytesToTake(hasCaller = false), bytesToTake(hasCaller = true))
    }
}
