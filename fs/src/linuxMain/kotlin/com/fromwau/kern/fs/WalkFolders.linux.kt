package com.fromwau.kern.fs

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.utf8Size
import kotlinx.io.files.Path
import platform.posix.PATH_MAX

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
    override fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError> {
        // Looked up by its full path, so an entry the system cannot name by path fails at its lookup as it always did.
        if (entry.toString().utf8Size() >= PATH_MAX) return SystemLookups.ownInfo(entry)
        entry.refusedPath()?.let { return it }
        return try {
            Ok(level.infoOf(entry.name))
        } catch (e: Exception) {
            entry.inaccessibleUnlessGone(e)
        }
    }

    override fun close() {
        level.close()
    }
}
