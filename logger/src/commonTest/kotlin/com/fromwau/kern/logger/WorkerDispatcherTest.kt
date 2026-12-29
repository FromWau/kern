package com.fromwau.kern.logger

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** What a piece of the worker leaves behind on a thread it shares with the app's own code. */
class WorkerDispatcherTest {
    private object Here : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
    }

    private val dispatcher = WorkerDispatcher(Here, Mailbox(), onStopped = {})

    @AfterTest
    fun cleanup() {
        threadMarks()[Mark.REPORTING] = null
    }

    // On the JVM a full heap can end the call into onReport without the finally that clears the mark.
    @Test
    fun `a report that ended halfway leaves the thread free for the next one`() {
        dispatcher.dispatch(EmptyCoroutineContext, Runnable { threadMarks()[Mark.REPORTING] = true })

        assertFalse(isReporting)
    }

    @Test
    fun `a report that ended halfway and threw leaves the thread free for the next one`() {
        val thrown = try {
            dispatcher.dispatch(
                EmptyCoroutineContext,
                Runnable {
                    threadMarks()[Mark.REPORTING] = true
                    error("for a test")
                },
            )
            null
        } catch (e: IllegalStateException) {
            e
        }

        assertFalse(thrown == null)
        assertFalse(isReporting)
    }
}
