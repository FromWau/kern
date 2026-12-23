package com.fromwau.kern.logger

internal actual val overflowThrows: Boolean get() = false

internal actual fun requireRoomForFirstLogger(): Unit = Unit

internal actual fun requireRoomForFirstEntry(): Unit = Unit

internal actual fun requireRoomForFirstThrow(): Unit = Unit
