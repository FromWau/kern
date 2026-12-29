@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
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

/** What the coroutine library says of a coroutine it cannot go on with. The worker of a [SinkRunner] relies on it. */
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

    private data class Failure(val thrown: Throwable, val runsOn: ContinuationInterceptor?, val job: Job?)

    private class Around : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = Dispatchers.Default.dispatch(context, block)
    }

    @Test
    fun `a failure of the library is an Error and names the innermost scope the coroutine was in`() = runTest {
        val failures = CopyOnWriteArrayList<Failure>()
        val failing = FailingAfterPiece()
        val noting = CoroutineExceptionHandler { context, thrown ->
            failures += Failure(thrown, context[ContinuationInterceptor], context[Job])
        }
        val scope = CoroutineScope(SupervisorJob() + noting + failing)
        val inside = Around()
        var innermost: Job? = null

        // As the worker makes a send.
        val _ = scope.launch(Around()) {
            withTimeoutOrNull(1.minutes) {
                withContext(inside) {
                    innermost = coroutineContext[Job]
                    failing.failAfterThisPiece()
                    awaitCancellation()
                }
            }
        }

        eventually { failures.isNotEmpty() }
        val failure = failures.single()
        val _ = assertIs<Error>(failure.thrown)
        assertSame(inside, failure.runsOn)
        assertSame(innermost, failure.job)
        scope.cancel()
    }
}
