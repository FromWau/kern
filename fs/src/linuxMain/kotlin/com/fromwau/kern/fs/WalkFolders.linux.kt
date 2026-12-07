package com.fromwau.kern.fs

import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

internal actual fun openWalkFolder(real: Path): WalkHold = try {
    WalkHold.Held(LevelWalkFolder(openDescriptorLevel(real)))
} catch (_: LevelMoved) {
    WalkHold.Moved
} catch (_: Exception) {
    WalkHold.ByPath
}

/** A [WalkFolder] on a [Level] held open as a descriptor. */
private class LevelWalkFolder(
    private val level: Level,
) : WalkFolder {
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> =
        entry.ownInfoInHeld { level.infoOf(it) }

    override fun close() {
        level.close()
    }
}
