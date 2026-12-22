@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Has what the logger's tasks fail with reported by [report], which may block: only ever from inside a task. One that
 * cannot start fails on the thread that launches it, which may hold a lock every flush and close waits for, so the next
 * task to run reports that. Left uncaught, any of it would end an app on Android.
 */
internal class TaskFailures(
    val report: (Throwable) -> Unit,
) : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    private val kept = AtomicReference<Throwable?>(null)

    override fun handleException(context: CoroutineContext, exception: Throwable) = kept.store(exception)

    fun reportKept() {
        kept.exchange(null)?.let(report)
    }
}

/** Launches [block] as a task whose failure the [TaskFailures] of this scope report. */
internal fun CoroutineScope.launchTask(
    dispatcher: CoroutineDispatcher,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch(dispatcher) {
    val failures = coroutineContext[CoroutineExceptionHandler] as? TaskFailures ?: return@launch block()
    failures.reportKept()
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        failures.report(e)
    }
}
