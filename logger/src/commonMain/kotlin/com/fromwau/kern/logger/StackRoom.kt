package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** At 48, worker launches from a stack that had just overflowed still overflowed inside the dispatcher. */
private const val DEPTH = 200

/**
 * Fails here when the stack is nearly full, as it can be in a log call, rather than inside a dispatcher. One that fails
 * halfway may never run anything again, and the one the sinks use shares its threads with the app's `Dispatchers.IO`.
 */
internal fun requireStackRoom() {
    val _ = use(DEPTH, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
}

/** Launches [block] on a thread of the logger's, from a call whose stack may be nearly full. */
internal fun CoroutineScope.launchWithRoom(
    dispatcher: CoroutineDispatcher = sinkDispatcher(),
    block: suspend CoroutineScope.() -> Unit,
): Job {
    requireStackRoom()
    return launch(dispatcher, block = block)
}

// More parameters than registers, so each level takes about as much of the stack once compiled as before.
@Suppress("LongParameterList")
private fun use(
    depth: Int,
    a: Long,
    b: Long,
    c: Long,
    d: Long,
    e: Long,
    f: Long,
    g: Long,
    h: Long,
    i: Long,
    j: Long,
    k: Long,
    l: Long,
): Long = if (depth == 0) a + b + c + d + e + f + g + h + i + j + k + l else use(depth - 1, b, c, d, e, f, g, h, i, j, k, l, a) + 1
