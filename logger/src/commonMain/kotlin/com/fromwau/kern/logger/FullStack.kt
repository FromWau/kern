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

/**
 * Throws the engine's error on JS and Wasm where the stack has too little room for a call into a sink and what the
 * logger notes of it. To be called before anything changes, as on Wasm a full stack runs no `catch`, and nothing tells
 * afterwards how far a call got. Does nothing on the other platforms: a native program ends on a full stack, and on the
 * JVM the size of a frame differs too much between interpreted and compiled code for a check to say anything.
 */
internal expect fun requireStackRoom()
