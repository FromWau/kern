package com.fromwau.kern.socket

import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.onSuccess
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.cancellation.CancellationException

/** What [make] answers on [dispatcher], cancellably; what it made for a caller cancelled before taking it is closed. */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun <T : AutoCloseable, E : ResultError> madeOn(
    dispatcher: CoroutineDispatcher,
    make: suspend () -> Result<T, E>,
): Result<T, E> {
    val made = AtomicReference<T?>(null)
    try {
        return withContext(dispatcher) { make().onSuccess { made.store(it) } }
    } catch (cancelled: CancellationException) {
        // withContext drops the answer of a caller cancelled before it resumes.
        made.load()?.close()
        throw cancelled
    }
}
