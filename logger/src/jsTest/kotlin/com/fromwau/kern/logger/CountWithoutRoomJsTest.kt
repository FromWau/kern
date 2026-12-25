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

    /** Overflows the stack, then counts in each of the deepest frames on the way out, the only ones to throw it on. */
    private fun recurse(): Int = try {
        recurse() + 1
    } catch (e: Throwable) {
        // Firefox and WebKit take seconds to throw through every frame of a full stack.
        if (frames == 60) return 0
        frames += 1
        tries += 1
        try {
            installed.addWithoutRoom()
        } catch (_: Throwable) {
            thrown += 1
        }
        throw e
    }

    /** Starts [recurse] a little deeper for each [step], in frames of another size, so each overflow ends elsewhere. */
    private fun startDeeper(step: Int, a: Int = step, b: Int = step, c: Int = step): Int =
        if (step == 0) recurse() else startDeeper(step - 1, b, c, a) + 1

    @Test
    fun `a log call that failed is counted on a full stack without throwing`() {
        repeat(100) { step ->
            frames = 0
            try {
                val _ = startDeeper(step)
            } catch (_: Throwable) {
            }
        }

        assertEquals(6_000, tries)
        assertEquals(0, thrown)
        assertEquals(6_000, installed.health.value.dropped)
    }
}
