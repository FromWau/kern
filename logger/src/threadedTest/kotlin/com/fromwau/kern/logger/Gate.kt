package com.fromwau.kern.logger

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** Blocks a thread in [await] until [open]. */
internal class Gate {
    private val opened = CompletableDeferred<Unit>()

    val isOpen: Boolean
        get() = opened.isCompleted

    fun open() {
        val _ = opened.complete(Unit)
    }

    fun await(limit: Duration = 5.seconds) {
        val _ = runBlockingOrNull { withTimeoutOrNull(limit) { opened.await() } }
    }
}
