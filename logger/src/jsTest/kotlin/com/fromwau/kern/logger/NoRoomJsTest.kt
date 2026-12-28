package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** Calls to the logger on a full stack. JS alone, as Kotlin on Wasm cannot catch the engine's error for one. */
class NoRoomJsTest {
    private val logger = testLogger()
    private val sink = Recorder(capacity = 100_000)
    private val installed = logger.addOrFail(sink)
    private val log = logger.tag("app")

    // Plain fields, as counting must need no room either.
    private var framesLeft = 0
    private var tries = 0

    /** What each call returned; null where it threw. */
    private val answers = arrayOfNulls<Any>(MOST_CALLS)

    /** How many entries had no room before each call. */
    private val noRoomBefore = IntArray(MOST_CALLS + 1)

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Fills the stack, then makes [call] in each of the innermost calls on the way back. */
    private fun fillThen(call: (Int) -> Any): Int = try {
        fillThen(call) + 1
    } catch (_: Throwable) {
        if (framesLeft > 0) {
            framesLeft -= 1
            try {
                callHere(call)
            } catch (_: Throwable) {
            }
            throw FullStack
        }
        0
    }

    private fun callHere(call: (Int) -> Any) {
        noRoomBefore[tries] = installed.runner.noRoom
        // From here on there was a call.
        tries += 1
        answers[tries - 1] = call(tries - 1)
    }

    /** [fillThen] with frames that begin elsewhere for each [step], so that the calls run out of room elsewhere too. */
    private fun fillFrom(step: Int, call: (Int) -> Any): Int =
        if (step == 0) fillThen(call) else fillFrom(step - 1, call) + 1

    // Made beforehand, as a full stack has no room for it.
    private object FullStack : Throwable() {
        private fun readResolve(): Any = FullStack
    }

    private fun callOnFullStack(call: (Int) -> Any) {
        val _ = FullStack
        // V8 compiles a function at its first call, for which so full a stack has no room.
        repeat(WARM) { callHere(call) }
        repeat(ROUNDS) { round ->
            framesLeft = FRAMES
            val _ = fillFrom(round, call)
        }
        noRoomBefore[tries] = installed.runner.noRoom
    }

    @Test
    fun `every log call on a full stack is written or counted and told of`() = runTest {
        callOnFullStack { number -> log.i { "$number" } }
        log.i { "after" }

        val lost = assertIs<FlushError.Lost>(logger.awaitFlushed().errorOrNull()).lost.getValue(installed.name)
        val written = sink.messages.groupingBy { it }.eachCount()
        val booked = List(tries) { number ->
            val hasThrown = answers[number] == null
            val noRoom = noRoomBefore[number + 1] - noRoomBefore[number]
            (written["$number"] ?: 0) + noRoom + if (hasThrown) 1 else 0
        }
        assertEquals(emptyList(), booked.filter { it > 1 }, "written, counted or thrown twice")
        val uncounted = booked.count { it == 0 }
        assertTrue(uncounted <= MOST_UNCOUNTED, "$uncounted of $tries went silently")
        assertEquals(mapOf(DropCause.NO_ROOM to lost.count), installed.health.value.droppedBy)
        assertEquals(lost.count, sink.entries.sumOf { it.warnsOf ?: 0 })
        assertEquals("after", sink.messages.last())
    }

    @Test
    fun `a flush on a full stack is refused or done and a later one works`() = runTest {
        log.i { "queued" }
        assertRefusedOr(Ok(Flushed.FullyWritten)) { logger.flush() }

        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("queued"), sink.messages)
    }

    @Test
    fun `a close on a full stack is refused or done and a later one works`() = runTest {
        log.i { "queued" }
        assertRefusedOr(Ok(Unit)) { logger.close() }

        assertEquals(Ok(Unit), logger.awaitClosed())
        assertEquals(listOf("queued"), sink.messages)
        assertEquals(1, sink.closes)
    }

    /** That each [call] on a full stack returns [done] or a NoRoom, of which there are some. */
    private fun assertRefusedOr(done: Any, call: () -> Any) {
        callOnFullStack { call() }

        val answered = answers.take(tries).filterNotNull()
        val refused = setOf<Any>(Err(FlushError.NoRoom), Err(CloseError.NoRoom))
        assertEquals(emptySet(), answered.toSet() - refused - done)
        assertTrue(answered.any { it in refused }, "none was refused")
        // The others threw, as they had no room to begin.
        assertTrue(answered.size >= tries / 2, "${answered.size} of $tries were answered")
    }

    private companion object {
        const val FRAMES = 100
        const val ROUNDS = 2

        /**
         * How many entries may be neither written nor counted, nor thrown back at the app: 13 to 16 of each full stack
         * on Node.js. Counting one calls a getter for each field it reads there, for which these find no room either.
         */
        const val MOST_UNCOUNTED = 20 * ROUNDS
        const val WARM = 3
        const val MOST_CALLS = FRAMES * ROUNDS + WARM
    }
}
