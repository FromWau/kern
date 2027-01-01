package com.fromwau.kern.logger

import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Job

/** What the coroutine library fails with where a test has it run out of memory. */
internal const val NO_MEMORY = "for a test"

/**
 * Has the coroutine library run out of memory as it makes a scope: right after that became a child of the scope around
 * it, which then waits for it for ever.
 */
internal class ScopeFailures {
    // How many scopes are made until the one that fails; 0 for none.
    private val left = atomic(0)
    private val begun = atomic(0)

    /** Fails the scope number [count] from now on, of those made inside a coroutine. */
    fun failAt(count: Int) {
        left.value = count
    }

    /** [context] for a library that fails as this says. */
    fun failing(context: CoroutineContext): CoroutineContext = FailingContext(context, context[Job])

    /**
     * [recorder]'s sink, whose sends with these [numbers] fail as the library makes the [scope] of that number: the
     * first is that of the send's time. Each send after the first may take [laterTimeout].
     */
    fun losing(
        recorder: SendRecorder,
        vararg numbers: Int,
        scope: Int = 1,
        laterTimeout: Duration = recorder.timeout,
    ): LogSink {
        val sink = recorder.sink as SuspendingSink
        return object : SuspendingSink by sink {
            private var reads = 0

            // Read once for the error of a send that takes too long, and once as the send begins.
            override val timeout: Duration
                get() {
                    if (++reads % 2 == 0 && begun.incrementAndGet() in numbers) failAt(scope)
                    return if (reads > 2) laterTimeout else sink.timeout
                }
        }
    }

    private inner class FailingContext(private val behind: CoroutineContext, private val outermost: Job?) :
        CoroutineContext by behind {
        // A scope adds itself to its context right after it became a child.
        override fun plus(context: CoroutineContext): CoroutineContext {
            // Not a coroutine that another thread starts meanwhile, as the watch of a close.
            val isInside = context is Job && behind[Job] !== outermost
            if (isInside && left.value > 0 && left.decrementAndGet() == 0) throw Error(NO_MEMORY)
            return FailingContext(behind + context, outermost)
        }
    }
}
