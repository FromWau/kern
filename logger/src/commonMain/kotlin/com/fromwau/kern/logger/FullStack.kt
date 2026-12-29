package com.fromwau.kern.logger

import com.fromwau.kern.result.Result

/**
 * Runs [call], or [failed] with whatever that threw, with no call of its own in between: there may be no room for one.
 * On JS the check that a `catch` makes for a [Throwable] is such a call.
 */
internal expect inline fun <T> orWithoutRoom(call: () -> T, failed: (Throwable) -> T): T

/** Whether this is what the platform throws where the stack or the memory is full, found without a call. */
internal expect inline val Throwable.isNoRoom: Boolean

/** Whether this is a [Result.Error], found without a call: on JS `is` makes one. */
internal expect inline val Result<*, *>.isErrorWithoutCall: Boolean

// Measured, as an engine compiles this to far smaller frames than what it makes room for: 100 were too few in Firefox,
// and 600 in Node.js for a write that runs out of stack halfway before the engine has compiled what notes that.
private const val STEP_FRAMES = 800

/**
 * Throws the engine's error where the stack has too little room for a call into a sink and what the logger notes of it.
 * To be called before such a call begins, as nothing tells afterwards whether the sink got to do any of it.
 */
internal fun requireStackRoom() {
    val _ = descend(STEP_FRAMES)
}

private fun descend(frames: Int): Int = if (frames == 0) 0 else descend(frames - 1) + 1
