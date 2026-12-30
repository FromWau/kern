@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.logger

import kotlin.coroutines.CoroutineContext
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.js
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable

/** How many tasks run in a row before anything else in the program gets a turn. */
private const val TASKS_IN_A_ROW = 16

/**
 * Runs each task once whatever runs now has returned, in their order. Not Dispatchers.Default: a dispatch that finds
 * the stack full just as it asks for a turn leaves that believing it has one, and it runs nothing any more for as long
 * as the program lives, of the app's neither.
 */
internal object TurnDispatcher : CoroutineDispatcher() {
    private val tasks = ArrayDeque<Runnable>()
    private var hasTurn = false

    // Null once it has returned.
    private var running: Runnable? = null

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        // The turn first, as one with nothing to do does no harm, and a task without one waits for the next.
        if (!hasTurn) {
            runSoon(::run)
            hasTurn = true
        }
        tasks.addLast(block)
    }

    private fun run() {
        // Not in a finally, which on Wasm a full stack ends this without.
        runSoon(::endTurn)
        repeat(TASKS_IN_A_ROW) {
            val task = tasks.removeFirstOrNull() ?: return
            running = task
            task.run()
            running = null
        }
    }

    private fun endTurn() {
        val died = running
        running = null
        hasTurn = false
        if (tasks.isNotEmpty()) {
            runLater(::run)
            hasTurn = true
        }
        (died as? WatchedTask)?.died()
    }
}

/** Before any timer or input, once nothing of the program runs any more. */
internal fun runSoon(task: () -> Unit): Unit = js("queueMicrotask(() => task())")

/** After whatever else is due. No timer on Node.js, where one takes a whole tick of the clock, 16 ms on Windows. */
private fun runLater(task: () -> Unit): Unit = js(
    "{ if (typeof setImmediate === 'function') setImmediate(() => task()); else setTimeout(() => task(), 0); }",
)
