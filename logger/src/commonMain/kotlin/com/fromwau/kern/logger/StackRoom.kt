package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** At 48, worker launches from a stack that had just overflowed still overflowed inside the dispatcher. */
private const val DEPTH = 200

/** At 700, making the first logger from a stack that had just overflowed still broke its classes for good. */
private const val FIRST_LOGGER_DEPTH = 1000

/** The first entry and the first throw load fewer classes: they take 30 KB on the JVM, and this is 50 KB or more. */
private const val FIRST_ENTRY_DEPTH = 500

/**
 * Fails here when the stack is nearly full, as it can be in a log call, rather than inside a dispatcher. One that fails
 * halfway may never run anything again, and the one the sinks use shares its threads with the app's `Dispatchers.IO`.
 */
internal fun requireStackRoom(depth: Int = DEPTH) {
    val _ = use(depth, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit, Unit)
}

private var hasMadeLogger = false

/**
 * Fails here when the stack has no room to load what the first logger needs. On the JVM, Android and JS a class or
 * file whose initializer once ran out of stack can never be used again.
 */
internal fun requireRoomForFirstLogger() {
    if (hasMadeLogger) return
    requireStackRoom(FIRST_LOGGER_DEPTH)
    hasMadeLogger = true
}

/** As [requireRoomForFirstLogger], for what a logger does the first time after that. */
internal class FirstUse {
    private var isOver = false

    fun requireRoom() {
        if (isOver) return
        requireStackRoom(FIRST_ENTRY_DEPTH)
        isOver = true
    }
}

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
