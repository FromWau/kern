package com.fromwau.kern.test.support

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.coroutines.CoroutineContext

/**
 * A dispatcher running its tasks on [inner], which counts the tasks handed to it and tells whether one runs now, so a
 * test can tell that the code it hands a dispatcher ran there and not on its caller. Pass a `StandardTestDispatcher`
 * as [inner] to keep a `runTest` test on virtual time.
 */
@OptIn(ExperimentalAtomicApi::class)
public class CountingDispatcher(
    private val inner: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
) : CoroutineDispatcher() {
    private val handed = AtomicInt(0)
    private val running = AtomicInt(0)

    /** How many tasks were handed to this dispatcher. */
    public val dispatched: Int get() = handed.load()

    /** Whether one of this dispatcher's tasks runs now; true inside code that runs on it. */
    public val isRunning: Boolean get() = running.load() > 0

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        val _ = handed.incrementAndFetch()
        inner.dispatch(
            context,
            Runnable {
                val _ = running.incrementAndFetch()
                try {
                    block.run()
                } finally {
                    val _ = running.decrementAndFetch()
                }
            },
        )
    }
}
