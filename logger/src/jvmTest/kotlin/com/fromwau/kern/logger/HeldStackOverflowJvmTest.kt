package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The buffer of held entries on a full stack, called alone: a log call mostly finds the stack full before it. */
class HeldStackOverflowJvmTest {
    private val logger = testLogger()
    private val entry = internalEntry(LogLevel.INFO, "held")

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** Overflows the stack, holds one entry as the calls return, [above] calls from the top, and returns the depth. */
    private fun holdNearTheTop(above: Int): Int {
        val depth = try {
            holdNearTheTop(above)
        } catch (_: StackOverflowError) {
            0
        }
        if (depth == above) {
            try {
                val _ = logger.hold(entry, Sent(writer = null))
            } catch (_: StackOverflowError) {
                // As a log call catches it.
            }
        }
        return depth + 1
    }

    @Test
    fun `an entry held on a full stack breaks no replay`() {
        val _ = logger.addOrFail(Recorder())

        repeat(400) { round ->
            logger.holdUntilConfigured()
            // As many as are held at most, so the next one makes the oldest give way. More would hide a broken buffer.
            repeat(1_024) { val _ = logger.hold(entry, Sent(writer = null)) }
            val deep = Thread(null, { val _ = holdNearTheTop(above = round % 40) }, "deep", 256_000L + round * 64)
            deep.start()
            deep.join()

            assertEquals(Ok(Flushed.FullyWritten), logger.flush())
        }
    }
}
