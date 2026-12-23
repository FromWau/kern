package com.fromwau.kern.logger

import com.fromwau.kern.test.support.eventually
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CompletionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.InternalForInheritanceCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull

class MailboxTest {
    private val mailbox = Mailbox<String>()

    @Test
    fun `the newest letter alone is taken`() = runTest {
        mailbox.put("old")
        mailbox.put("new")

        assertEquals("new", mailbox.take())
        assertEquals(null, withTimeoutOrNull(1.milliseconds) { mailbox.take() })
    }

    @Test
    fun `a letter ends a wait`() = runTest {
        val taken = async(start = CoroutineStart.UNDISPATCHED) { mailbox.take() }

        mailbox.put("letter")

        assertEquals("letter", taken.await())
    }

    @Test
    fun `a wait given up takes no letter`() = runTest {
        assertEquals(null, withTimeoutOrNull(1.milliseconds) { mailbox.take() })

        mailbox.put("letter")

        assertEquals("letter", mailbox.take())
    }

    /** Fails the first wait of its coroutine once that is set up, as a full heap can. */
    @OptIn(InternalCoroutinesApi::class, InternalForInheritanceCoroutinesApi::class)
    private class FailingOnce(private val job: Job) : Job by job {
        private val isDue = atomic(true)

        // Delegated as well, these would give the coroutine the job itself.
        override fun <R> fold(initial: R, operation: (R, CoroutineContext.Element) -> R): R = operation(initial, this)

        @Suppress("UNCHECKED_CAST")
        override fun <E : CoroutineContext.Element> get(key: CoroutineContext.Key<E>): E? =
            if (key == Job) this as E else null

        override fun minusKey(key: CoroutineContext.Key<*>): CoroutineContext =
            if (key == Job) EmptyCoroutineContext else this

        override fun invokeOnCompletion(
            onCancelling: Boolean,
            invokeImmediately: Boolean,
            handler: CompletionHandler,
        ): DisposableHandle {
            if (isDue.compareAndSet(expect = true, update = false)) throw RanOut()
            return job.invokeOnCompletion(onCancelling, invokeImmediately, handler)
        }
    }

    private class RanOut : Error("the heap is full")

    @Test
    fun `a coroutine goes on after a wait that failed`() = runTest {
        val taken = atomic(emptyList<String>())
        // All in one function, whose waits share what the coroutine library keeps for the next one.
        val block: suspend () -> Unit = {
            repeat(3) {
                val letter = try {
                    mailbox.take()
                } catch (_: RanOut) {
                    "failed"
                }
                taken.value += letter
            }
        }
        block.startCoroutine(Continuation(Dispatchers.Default + FailingOnce(Job())) { })

        eventually { taken.value == listOf("failed") }
        mailbox.put("first")
        eventually { taken.value == listOf("failed", "first") }
        mailbox.put("second")
        eventually { taken.value == listOf("failed", "first", "second") }
    }
}
