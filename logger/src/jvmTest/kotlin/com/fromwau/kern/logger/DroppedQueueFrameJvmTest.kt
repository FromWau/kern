package com.fromwau.kern.logger

import com.fromwau.kern.test.support.DROPPED_FRAME
import com.fromwau.kern.test.support.DROPPED_FRAME_ARGS
import com.fromwau.kern.test.support.DroppedFrames
import kotlin.system.exitProcess
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val FINE = "fine"
private const val NOTHING_ENDED = "nothing ended"

/**
 * Has the JVM end the step that takes the last entry of a level out of a full queue, on a full heap, and prints what
 * the queue then says of the entries it was given: where each is, or that its count is broken. Every step before that
 * left the level an entry, so the JIT may have no code for a level that runs empty, and then needs an object back there
 * that it left out.
 */
internal object DroppedQueueFrameProgram {
    private const val CALLS = 1_000_000

    private class LeftOut(val number: Long)

    private val queue = EntryQueue(capacity = 2, DropPolicy.Wait(1.seconds))
    private var last: Offered.Waiting? = null
    private var isLast = false
    private var kept: Any? = null
    private var calls = 0L
    private var offered = 0L
    private var dropped = 0L

    /** The method that ends, with all of the queue that the JIT makes a part of it. */
    @JvmStatic
    fun leaveLine(caller: Offered.Waiting) {
        val leftOut = LeftOut(calls)
        val _ = queue.leaveLine(caller)
        // New to the JIT as well, so that the method ends here where it did not in the queue.
        if (isLast) kept = leftOut
        calls += leftOut.number and 1
    }

    private fun offer(level: LogLevel): Offered {
        offered++
        return queue.offer(LogEntry(Instant.DISTANT_PAST, "app", level, "line"))
    }

    private fun inLine(level: LogLevel) = offer(level) as Offered.Waiting

    private fun countDropped() = queue.takeDropped { gap, _ -> dropped += gap.count }

    @JvmStatic
    fun main(args: Array<String>) {
        // Made and run ahead, as a class that loads later has the JVM throw compiled code away.
        val leaveOnFullHeap = {
            DroppedFrames.fillIfAsked()
            leaveLine(checkNotNull(last))
        }
        repeat(2) { val _ = offer(LogLevel.INFO) }
        last = inLine(LogLevel.INFO)
        leaveOnFullHeap()
        repeat(CALLS) { leaveLine(inLine(LogLevel.INFO)) }
        // From here on one of each level waits. What was dropped is not counted yet, as the first after that would be
        // new to the JIT too.
        // Not by the method that is to end, whose compiled code a level new to it would throw away.
        val _ = queue.leaveLine(inLine(LogLevel.WARN))
        val caller = inLine(LogLevel.WARN)
        last = caller

        isLast = true

        val thrown = DroppedFrames.endOne(leaveOnFullHeap)

        // As the log call does where that threw.
        val _ = queue.leaveLine(caller)
        countDropped()
        val size = queue.size
        val left = generateSequence { queue.take(limit = 1)?.also(queue::settle) }.count()
        val told = "of $offered entries $dropped dropped and $left left, with a size of $size"
        println(
            when {
                offered != dropped + left && !queue.isCountBroken || size != left -> told
                thrown?.message?.contains(DROPPED_FRAME) != true -> NOTHING_ENDED
                else -> FINE
            },
        )
        exitProcess(0)
    }
}

class DroppedQueueFrameJvmTest {
    @Test
    fun `no entry vanishes unsaid where a full heap ends the step that drops it`() {
        val outputs = outputsOf(
            List(4) { listOf(DroppedQueueFrameProgram::class.java.name) },
            heap = "64m",
            limit = 60.seconds,
            withStandardError = false,
            jvmArgs = DROPPED_FRAME_ARGS + listOf(
                "-XX:MaxInlineLevel=40",
                "-XX:CompileCommand=inline,com.fromwau.kern.logger.EntryQueue*::*",
                "-XX:CompileCommand=dontinline,com.fromwau.kern.logger.DroppedQueueFrameProgram::leaveLine",
            ),
        ).map { it?.trim() }

        assertEquals(emptyList(), outputs.filterNot { it == FINE || it == NOTHING_ENDED })
        assertContains(outputs, FINE, "nothing to test: no method ended")
    }
}
