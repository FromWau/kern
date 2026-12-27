package com.fromwau.kern.logger

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async

/** At 48, worker launches from a stack that had just overflowed still overflowed inside the dispatcher. */
private const val DEPTH = 200

/** Room for a launch a few calls further down, for what must not be begun where that launch would find too little. */
internal const val DEPTH_BEFORE_LAUNCH = DEPTH + 50

/** Room for all that a flush or close does on its caller's stack, which looks for [DEPTH_BEFORE_LAUNCH] on its way. */
private const val DEPTH_BEFORE_WAIT = DEPTH_BEFORE_LAUNCH + 50

/**
 * Fails here when the stack is nearly full, as it can be in a log call, rather than inside a dispatcher. One that fails
 * halfway may never run anything again, and the one the sinks use shares its threads with the app's `Dispatchers.IO`.
 */
internal fun requireStackRoom(depth: Int = DEPTH) {
    if (isRoomChecked(depth)) return
    // Not Unit, whose own initializer would then be the first to run out of stack.
    val _ = use(depth, "", "", "", "", "", "", "", "", "", "", "", "")
}

/**
 * Whether a flush or close may begin. One that ran out of stack halfway would count entries wrongly or leave a worker
 * asleep, so without room it changes nothing.
 */
internal fun hasRoomToWait(): Boolean = try {
    requireStackRoom(DEPTH_BEFORE_WAIT)
    true
} catch (_: Throwable) {
    false
}

/**
 * Checks in the target's own way for room as large as [depth] levels of [use], and throws without it. False where the
 * target has no way of its own, so that [use] is to find out. True without a look where a check could not help.
 */
internal expect fun isRoomChecked(depth: Int): Boolean

// Each is set once the work it stands for is done, not before: another thread that reads it needs no room any more.
// Without an initializer, as this file is the first thing a full stack meets.
internal var hasMadeLogger = false
internal var hasLogged = false
internal var hasReportedThrow = false
internal var hasRendered = false

/**
 * Called before [Log] is made. On the JVM, Android, JS and Wasm a class or file whose initializer once ran out of stack
 * can never be used again, so without room this loads it elsewhere or throws.
 */
internal expect fun makeRoomForLog()

/**
 * As [makeRoomForLog], for what any logger loads and what a sink or a format made before it does, until
 * [hasMadeLogger]. Runs within the making of [Log] too.
 */
internal expect fun makeRoomForLogger()

/** As [makeRoomForLog], for what an entry loads, until [hasLogged]. */
internal expect fun makeRoomForEntry()

/** As [makeRoomForLog], for what the report of a throw loads, until [hasReportedThrow]. */
internal expect fun makeRoomForThrow()

/**
 * As [makeRoomForLog], for what [renderSample] loads, until [hasRendered]. On JS and Wasm also before each flush or
 * close writes on the caller's stack, since a sink loads what it needs at its first write.
 */
internal expect fun makeRoomForRendering()

/**
 * Renders an entry with something in every place, so that no part of a later one is the first of its kind on a stack
 * that may be full. For your own calls: a sink renders on its worker, or on JS and Wasm after a check of its own.
 */
internal fun renderSample() {
    makeRoomForRendering()
    // The thread that loads for a stack without room did it.
    if (hasRendered) return
    val sample = internalEntry(
        LogLevel.INFO,
        "sample",
        fields = mapOf(
            "text" to "a",
            "number" to 1,
            "decimal" to 1.5,
            "flag" to true,
            "none" to null,
            "list" to listOf(1),
        ),
        throwable = IllegalStateException(),
    ).copy(error = SinkError.ClosedAlready)
    try {
        val _ = sample.toTextLine(systemLocalClock())
        val _ = sample.toJsonLine()
        val _ = sample.body()
        val _ = sample.summary()
    } catch (_: Throwable) {
        // The line your code asked for says what is wrong, and a logger that never renders needs none of this.
    }
    hasRendered = true
}

/** Launches [block] on a thread of the logger's, from a call whose stack may be nearly full. */
internal fun CoroutineScope.launchWithRoom(
    dispatcher: CoroutineDispatcher = sinkDispatcher(),
    block: suspend CoroutineScope.() -> Unit,
): Job {
    requireStackRoom()
    return launchTask(dispatcher, block)
}

/** [launchWithRoom] for a [block] whose result is waited for. */
internal fun <T> CoroutineScope.asyncWithRoom(block: suspend CoroutineScope.() -> T): Deferred<T> {
    requireStackRoom()
    return async(sinkDispatcher(), block = block)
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
