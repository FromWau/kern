package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** At 48, worker launches from a stack that had just overflowed still overflowed inside the dispatcher. */
private const val DEPTH = 200

/**
 * Fails here when the stack is nearly full, as it can be in a log call, rather than inside a dispatcher. One that fails
 * halfway may never run anything again, and the one the sinks use shares its threads with the app's `Dispatchers.IO`.
 */
internal fun requireStackRoom(depth: Int = DEPTH) {
    if (!overflowThrows) return
    val _ = use(depth, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit)
}

/**
 * Whether code that runs out of stack gets an exception. On Kotlin/Native the process ends, so a check could only end
 * one whose stack had room enough.
 */
internal expect val overflowThrows: Boolean

/**
 * Called before anything of the first logger loads. On the JVM, Android, JS and Wasm a class or file whose initializer
 * once ran out of stack can never be used again, so without room this loads it elsewhere or throws.
 */
internal expect fun requireRoomForFirstLogger()

/** As [requireRoomForFirstLogger], for what the first entry loads after that. */
internal expect fun requireRoomForFirstEntry()

/** As [requireRoomForFirstEntry], for the first report of a throw. */
internal expect fun requireRoomForFirstThrow()

/** Launches [block] on a thread of the logger's, from a call whose stack may be nearly full. */
internal fun CoroutineScope.launchWithRoom(
    dispatcher: CoroutineDispatcher = sinkDispatcher(),
    block: suspend CoroutineScope.() -> Unit,
): Job {
    requireStackRoom()
    return launchTask(dispatcher, block)
}

// Every parameter is read after the call, so compiled code keeps them all on the stack too. Measured on the JVM, a level
// takes 104 bytes compiled and 208 interpreted.
@Suppress("LongParameterList", "ComplexCondition")
private fun use(
    depth: Int,
    a: Any,
    b: Any,
    c: Any,
    d: Any,
    e: Any,
    f: Any,
    g: Any,
    h: Any,
    i: Any,
    j: Any,
    k: Any,
    l: Any,
): Any {
    if (depth == 0) return a
    val end = use(depth - 1, b, c, d, e, f, g, h, i, j, k, l, a)
    val isSame = end === a && end === b && end === c && end === d && end === e && end === f &&
        end === g && end === h && end === i && end === j && end === k && end === l
    return if (isSame) end else a
}
