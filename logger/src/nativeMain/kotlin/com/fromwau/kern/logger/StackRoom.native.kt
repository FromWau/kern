package com.fromwau.kern.logger

// A full stack ends the process, so a check could only end one whose stack had room enough.
internal actual fun isRoomChecked(depth: Int): Boolean = true

internal actual fun makeRoomForLog(): Unit = Unit

internal actual fun makeRoomForLogger(): Unit = Unit

internal actual fun makeRoomForEntry(): Unit = Unit

internal actual fun makeRoomForThrow(): Unit = Unit

internal actual fun makeRoomForRendering(): Unit = Unit
