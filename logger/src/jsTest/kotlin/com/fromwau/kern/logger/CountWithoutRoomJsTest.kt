package com.fromwau.kern.logger

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CountWithoutRoomJsTest {
    private val logger = testLogger()
    private val installed = logger.addOrFail(Recorder())

    // Plain Int fields, as counting here must make no call either.
    private var frames = 0
    private var tries = 0
    private var thrown = 0

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Overflows the stack, then counts in each of the deepest frames on the way out. */
    private fun recurse(): Int = try {
        recurse() + 1
    } catch (e: Throwable) {
        if (frames < 60) {
            frames += 1
            tries += 1
            try {
                installed.countWithoutRoom()
            } catch (_: Throwable) {
                thrown += 1
            }
        }
        throw e
    }

    @Test
    fun `a log call that failed is counted on a full stack without throwing`() {
        repeat(20) {
            frames = 0
            try {
                val _ = recurse()
            } catch (_: Throwable) {
            }
        }

        assertEquals(1_200, tries)
        assertEquals(0, thrown)
        assertEquals(1_200, installed.health.value.dropped)
    }
}
