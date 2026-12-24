@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ThreadContextElement
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** What the coroutine library says of a coroutine it fails to go on with, which [WorkerDispatcher] relies on. */
class StoppedCoroutineJvmTest {
    /** Fails the library right after it ran a piece of a coroutine, as a full heap may. */
    private class FailingAfterPiece :
        AbstractCoroutineContextElement(Key),
        ThreadContextElement<Unit> {
        // The piece before may still be ending on another thread, which must not fail instead.
        private val failing = AtomicReference<Thread?>(null)

        fun failAfterThisPiece() {
            failing.store(Thread.currentThread())
        }

        override fun updateThreadContext(context: CoroutineContext) = Unit

        override fun restoreThreadContext(context: CoroutineContext, oldState: Unit) {
            if (!failing.compareAndSet(Thread.currentThread(), null)) return
            throw OutOfMemoryError("for a test")
        }

        companion object Key : CoroutineContext.Key<FailingAfterPiece>
    }

    private class Recording(private val stopped: MutableList<Job?>) : StoppableDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.Default.dispatch(context, block)

        override fun stopped(context: CoroutineContext) {
            stopped += context[Job]
        }
    }

    @Test
    fun `a failure of the library is an Error and names the innermost scope the coroutine was in`() = runTest {
        val stopped = CopyOnWriteArrayList<Job?>()
        val failing = FailingAfterPiece()
        val scope = CoroutineScope(SupervisorJob() + TaskFailures {} + failing)
        var timing: Job? = null

        val _ = scope.launch(Recording(stopped)) {
            withContext(Recording(stopped)) {
                withTimeoutOrNull(1.minutes) {
                    timing = coroutineContext[Job]
                    // The first piece in here still counts as one of the scope around it.
                    yield()
                    failing.failAfterThisPiece()
                    awaitCancellation()
                }
            }
        }

        eventually { stopped.isNotEmpty() }
        assertEquals(1, stopped.size)
        assertSame(timing, stopped.single())
        scope.cancel()
    }
}
