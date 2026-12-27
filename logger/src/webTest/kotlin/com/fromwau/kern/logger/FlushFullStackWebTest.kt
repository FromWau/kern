package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest

class FlushFullStackWebTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Runs [call] where there is no longer room for [levels] of the logger's own check. */
    private fun withLess(levels: Int, call: () -> Unit): Int {
        val hasMore = try {
            requireStackRoom(levels)
            true
        } catch (_: Throwable) {
            false
        }
        if (hasMore) return withLess(levels, call) + 1
        call()
        return 0
    }

    @Test
    fun `the worker writes the queue after a flush found too little stack`() = runTest {
        val sink = Recorder()
        val _ = logger.addOrFail(sink)
        val flush = { val _ = logger.flush(1.seconds) }
        logger.tag("app").i { "first" }
        // V8 compiles a function at its first call, for which so full a stack may have no room.
        try {
            val _ = withLess(300, flush)
        } catch (_: Throwable) {
        }
        flush()

        listOf(150, 200, 220, 240, 300).forEachIndexed { round, room ->
            logger.tag("app").i { "queued" }
            val _ = withLess(room, flush)
            // Without another call to the logger, which would put a new worker in place.
            eventually { sink.messages.size == round + 2 }
        }

        assertEquals(6, sink.messages.size)
    }
}
