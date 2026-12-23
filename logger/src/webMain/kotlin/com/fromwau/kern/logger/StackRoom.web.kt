package com.fromwau.kern.logger

/** Measured on Node.js: loading the first logger takes the stack of about 220 levels on Wasm and of 240 on JS. */
private const val FIRST_LOGGER_DEPTH = 250

internal actual val overflowThrows: Boolean get() = true

private var isMakingLog = false

internal actual fun makeRoomForLog() {
    requireStackRoom(FIRST_LOGGER_DEPTH)
    isMakingLog = true
}

internal actual fun makeRoomForLogger() {
    // A little deeper than the check for Log, this one could fail and break Log for good.
    if (!isMakingLog) requireStackRoom(FIRST_LOGGER_DEPTH)
}

// None of these loads anything that a full stack broke when it was tried at every depth.
internal actual fun makeRoomForEntry(): Unit = Unit

internal actual fun makeRoomForThrow(): Unit = Unit

internal actual fun makeRoomForRendering(): Unit = Unit
