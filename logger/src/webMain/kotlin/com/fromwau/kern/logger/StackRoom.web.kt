package com.fromwau.kern.logger

/** Measured on Node.js: loading the first logger takes the stack of about 220 levels on Wasm and of 240 on JS. */
private const val FIRST_LOGGER_DEPTH = 250

internal actual val overflowThrows: Boolean get() = true

private var hasMadeLogger = false

internal actual fun requireRoomForFirstLogger() {
    if (hasMadeLogger) return
    requireStackRoom(FIRST_LOGGER_DEPTH)
    hasMadeLogger = true
}

// Neither loads anything that a full stack broke when it was tried at every depth.
internal actual fun requireRoomForFirstEntry(): Unit = Unit

internal actual fun requireRoomForFirstThrow(): Unit = Unit
