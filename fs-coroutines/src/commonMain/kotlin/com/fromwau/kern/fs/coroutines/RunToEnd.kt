package com.fromwau.kern.fs.coroutines

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** What [block] answers on [dispatcher], waited for to its end even by a cancelled caller, who gets it to release. */
internal suspend fun <T> runToEnd(
    dispatcher: CoroutineDispatcher,
    block: () -> T,
): T =
    // withContext alone drops the answer for a caller cancelled before it resumes, even under NonCancellable, and with
    // it a watch or lock the block opened, never to be closed.
    withContext(NonCancellable) { withContext(dispatcher) { block() } }
