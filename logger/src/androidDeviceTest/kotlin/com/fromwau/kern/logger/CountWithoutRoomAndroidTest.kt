package com.fromwau.kern.logger

import org.junit.After
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** On Android's own runtime, which has its own way to run a full stack and a monitor. */
class CountWithoutRoomAndroidTest {
    private val logger = testLogger()
    private val installed = logger.addOrFail(Recorder())

    @After
    fun cleanup() = logger.removeAll()

    /** What one thread did, in fields alone, as counting must find no call to make on a full stack. */
    private class Tally {
        @JvmField
        var frames = 0

        @JvmField
        var tries = 0

        @JvmField
        var thrown = 0
    }

    /** Overflows the stack, then counts in each of the deepest frames on the way out. */
    private fun recurse(tally: Tally): Int = try {
        recurse(tally) + 1
    } catch (e: StackOverflowError) {
        if (tally.frames < 60) {
            tally.frames += 1
            tally.tries += 1
            try {
                installed.countWithoutRoom()
            } catch (_: Throwable) {
                tally.thrown += 1
            }
        }
        throw e
    }

    @Test
    fun `log calls that fail on several full stacks at once are all counted and none throws`() {
        val tallies = List(8) { Tally() }
        val threads = tallies.map { tally ->
            thread {
                repeat(50) {
                    tally.frames = 0
                    try {
                        val _ = recurse(tally)
                    } catch (_: StackOverflowError) {
                    }
                }
            }
        }
        threads.forEach { it.join() }

        val tries = tallies.sumOf { it.tries }
        assertTrue(tries > 0, "nothing overflowed")
        assertEquals(0, tallies.sumOf { it.thrown })
        assertEquals(tries.toLong(), installed.health.value.dropped)
    }
}
