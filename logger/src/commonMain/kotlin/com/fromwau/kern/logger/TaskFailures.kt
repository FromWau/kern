@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.ContinuationInterceptor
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
 * task to run has that reported. Left uncaught, any of it would end an app on Android.
 */
internal class TaskFailures(
    val report: (Throwable) -> Unit,
) : AbstractCoroutineContextElement(CoroutineExceptionHandler), CoroutineExceptionHandler {
    private val kept = AtomicReference<Throwable?>(null)

    override fun handleException(context: CoroutineContext, exception: Throwable) {
        kept.store(exception)
        // The library's own Error, for a coroutine it cannot go on with: what a handler throws comes in an Exception.
        if (exception is Error) (context[ContinuationInterceptor] as? StoppableDispatcher)?.stopped(context)
    }

    /** Reports what was kept in a task of [scope] of its own, so a report that blocks or throws holds up no other. */
    fun reportKept(scope: CoroutineScope) {
        if (kept.load() == null) return
        val failure = kept.exchange(null) ?: return
        try {
            val _ = scope.launch { report(failure) }
        } catch (_: Throwable) {
            // Left to the next task: trying again here could go on for as long as no thread can be had.
            kept.store(failure)
        }
    }
}

/** Launches [block] as a task whose failure the [TaskFailures] of this scope report. For [launchWithRoom] alone. */
internal fun CoroutineScope.launchTask(
    dispatcher: CoroutineDispatcher,
    block: suspend CoroutineScope.() -> Unit,
): Job = launch(dispatcher) {
    // On the JVM a full heap can end a call into onReport without its finally, in a task before this one or in this
    // one. What the logger reports later from this pooled thread would then never reach onReport. Without threads a flush
    // inside onReport may run this in place, where clearing the mark would let onReport call itself.
    val marks = threadMarks()
    if (hasThreads) marks[Mark.REPORTING] = null
    val failures = coroutineContext[CoroutineExceptionHandler] as? TaskFailures ?: return@launch block()
    failures.reportKept(scope = this@launchTask)
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        failures.report(e)
    } finally {
        if (hasThreads) marks[Mark.REPORTING] = null
    }
}
