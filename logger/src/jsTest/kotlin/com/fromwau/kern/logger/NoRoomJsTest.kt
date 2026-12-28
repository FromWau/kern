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
    private val sink = Recorder()
    private val installed = logger.addOrFail(sink)
    private val log = logger.tag("app")

    // Plain fields, as counting must need no room either.
    private var framesLeft = FRAMES
    private var thrown = 0

    @AfterTest
    fun cleanup() = logger.removeAll()

    /** Fills the stack, then makes [call] in each of the innermost calls on the way back. */
    private fun fillThen(call: () -> Unit): Int = try {
        fillThen(call) + 1
    } catch (_: Throwable) {
        if (framesLeft > 0) {
            framesLeft -= 1
            try {
                call()
            } catch (_: Throwable) {
                thrown += 1
            }
            throw FullStack
        }
        0
    }

    // Made beforehand, as a full stack has no room for it.
    private object FullStack : Throwable() {
        private fun readResolve(): Any = FullStack
    }

    @Test
    fun `log calls on a full stack are counted and later ones are written`() = runTest {
        val _ = FullStack
        // V8 compiles a function at its first call, for which so full a stack may have no room.
        val logTooDeep = { log.i { "too deep" } }
        val _ = fillThen(logTooDeep)
        val _ = logger.awaitFlushed()
        val before = installed.health.value.dropped
        framesLeft = FRAMES
        thrown = 0

        val _ = fillThen(logTooDeep)
        log.i { "after" }

        val lost = assertIs<FlushError.Lost>(logger.awaitFlushed().errorOrNull()).lost.getValue(installed.name)
        assertTrue(lost.count > before)
        assertEquals("after", sink.messages.last())
        assertTrue(thrown < FRAMES / 10, "$thrown calls could not even begin")
    }

    @Test
    fun `a flush on a full stack is refused or done and a later one works`() = runTest {
        log.i { "queued" }
        val answers = mutableListOf<Any>()

        val _ = fillThen { answers += logger.flush() }

        assertEquals(emptySet(), answers.toSet() - setOf<Any>(Err(FlushError.NoRoom), Ok(Flushed.FullyWritten)))
        assertEquals(Ok(Flushed.FullyWritten), logger.awaitFlushed())
        assertEquals(listOf("queued"), sink.messages)
    }

    private companion object {
        const val FRAMES = 300
    }
}
