package com.fromwau.kern.logger

internal actual val overflowThrows: Boolean get() = false

internal actual fun makeRoomForLog(): Unit = Unit

internal actual fun makeRoomForLogger(): Unit = Unit

internal actual fun makeRoomForEntry(): Unit = Unit

internal actual fun makeRoomForThrow(): Unit = Unit

internal actual fun makeRoomForRendering(): Unit = Unit
