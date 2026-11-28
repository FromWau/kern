package com.fromwau.kern.permissions

import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicReference

/** The permission dialog that is open, and the answer [close] hands its request; [Asks] keeps them one at a time. */
internal class Dialogs<A> {
    private val open = AtomicReference<CompletableDeferred<A>?>(null)

    /** Runs [show], and answers what [close] is given for the dialog it showed. */
    suspend fun show(show: () -> Unit): A {
        val answer = CompletableDeferred<A>()
        open.set(answer)
        show()
        return answer.await()
    }

    /** Answers the open dialog's request with [answer]; with no dialog open it is dropped. */
    fun close(answer: A) {
        open.getAndSet(null)?.complete(answer)
    }
}
