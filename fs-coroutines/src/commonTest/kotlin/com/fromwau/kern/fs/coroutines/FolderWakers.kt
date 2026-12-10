package com.fromwau.kern.fs.coroutines

import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/**
 * The next wake that tells of something, passing over the quiet ones, such as a batch holding only the stage a write
 * makes beside the file; fails after 10 seconds.
 */
internal suspend fun FolderWaker.nextNews(): Wake = withTimeout(10.seconds) {
    var wake = next(WatchWaits)
    while (wake == Wake.Quiet) wake = next(WatchWaits)
    wake
}
