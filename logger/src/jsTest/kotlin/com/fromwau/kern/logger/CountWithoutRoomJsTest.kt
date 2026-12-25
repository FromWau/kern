package com.fromwau.kern.logger

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CountWithoutRoomJsTest {
    private val logger = testLogger()
    private val installed = logger.addOrFail(Recorder())

    // Plain Int fields, as counting here must make no call either.
    private var framesLeft = 0
    private var frames = 0
    private var tries = 0
    private var thrown = 0

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Fills the stack, gives [ROOM] of its deepest frames back, and calls [fillTheRest] from there. */
    private fun fillOnce(): Int = try {
        fillOnce() + 1
    } catch (e: Throwable) {
        // Thrown on no further: a browser takes seconds to throw through every frame of a full stack.
        if (framesLeft == 0) return fillTheRest()
        framesLeft -= 1
        throw e
    }

    /** Overflows what is left of the stack in 100 ways, each ending elsewhere. */
    private fun fillTheRest(): Int {
        repeat(100) { step ->
            frames = 0
            try {
                val _ = startDeeper(step)
            } catch (_: Throwable) {
            }
        }
        return 0
    }

    /** Starts [recurse] a little deeper for each [step], in frames of another size. */
    private fun startDeeper(step: Int, a: Int = step, b: Int = step, c: Int = step): Int =
        if (step == 0) recurse() else startDeeper(step - 1, b, c, a) + 1

    /** Overflows the stack, then counts in each of the deepest frames on the way out. */
    private fun recurse(): Int = try {
        recurse() + 1
    } catch (e: Throwable) {
        if (frames < 60) {
            frames += 1
            tries += 1
            try {
                installed.addWithoutRoom()
            } catch (_: Throwable) {
                thrown += 1
            }
        }
        throw e
    }

    @Test
    fun `a log call that failed is counted on a full stack without throwing`() {
        framesLeft = ROOM

        val _ = fillOnce()

        assertEquals(6_000, tries)
        assertEquals(0, thrown)
        assertEquals(6_000, installed.health.value.dropped)
    }

    private companion object {
        /** More than the 160 frames of the overflows, as Chromium's compiler makes those of [fillOnce] far smaller. */
        const val ROOM = 2_000
    }
}
