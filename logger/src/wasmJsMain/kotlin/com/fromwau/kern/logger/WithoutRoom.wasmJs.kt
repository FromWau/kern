package com.fromwau.kern.logger

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addWithoutRoom() {
    failedWithoutRoom += 1
}

@Suppress("NOTHING_TO_INLINE")
internal actual inline fun InstalledSink.addedWithoutRoom(): Int = failedWithoutRoom
