package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Far above 48, with which a launch still overflowed inside the dispatcher in ColdStackOverflowJvmTest. */
private const val LAUNCH_DEPTH = 200

/** So much more that a thread whose stack has just overflowed has to leave what filled it first. */
internal const val MEND_DEPTH: Int = 600

/**
 * Fails here when the stack is nearly full, as it can be in a log call, rather than inside a dispatcher. One that fails
 * halfway may never run anything again, and the one the sinks use shares its threads with the app's `Dispatchers.IO`.
 */
internal fun requireStackRoom(depth: Int = LAUNCH_DEPTH) {
    val _ = use(depth, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)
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
