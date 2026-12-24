@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeMark
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

internal actual fun sinkDispatcher(): CoroutineDispatcher = Dispatchers.Default

internal actual val hasThreads: Boolean = false

internal actual fun parkUntil(thread: ParkableThread, limit: TimeMark, isDone: () -> Boolean): Unit =
    error("no thread waits here")

// Not withTimeoutOrNull, whose timer keeps Node.js running and cannot be reached.
internal actual suspend fun withinLimit(limit: Duration, wait: suspend () -> Unit): Unit = coroutineScope {
    val waiting = launch { wait() }
    // A longer time than a timer takes would end at once.
    val millis = (limit + 999_999.nanoseconds).inWholeMilliseconds.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    val timer = startTimerThatKeepsNothingRunning(millis) { waiting.cancel() }
    try {
        waiting.join()
    } finally {
        stopTimer(timer)
    }
}

// A browser's timer is a number, which has no unref and needs none.
private fun startTimerThatKeepsNothingRunning(millis: Int, onEnd: () -> Unit): JsAny = js(
    """(() => {
        const timer = setTimeout(() => onEnd(), millis);
        if (typeof timer.unref === 'function') timer.unref();
        return timer;
    })()""",
)

private fun stopTimer(timer: JsAny): Unit = js("clearTimeout(timer)")

// One thread, and a sink's write never suspends, so no other write can run while this is set.
internal actual var currentWriter: InstalledSink? = null

internal actual var isReporting: Boolean = false

internal actual var fieldsRun: FieldsRun? = null

internal actual fun keepInterrupt(thrown: Throwable): Unit = Unit

internal actual fun takeInterrupt(): Boolean = false

internal actual fun interruptAgain(): Unit = Unit

internal actual fun currentParkableThread(): ParkableThread = error("no thread waits here")

internal actual inline fun <T> aloneWithoutCall(guard: Any, block: () -> T): T = block()
