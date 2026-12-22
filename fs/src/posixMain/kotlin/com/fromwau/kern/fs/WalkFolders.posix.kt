package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.close
import platform.posix.stat

internal actual fun openWalkFolder(real: Path): WalkHold = try {
    WalkHold.Held(LevelWalkFolder(openLevel(real)))
} catch (_: LevelMoved) {
    WalkHold.Moved
} catch (_: Exception) {
    WalkHold.ByPath
}

internal actual fun openLookupFolder(path: Path): LookupFolder? = lookupFolderAt(WORKING_DIRECTORY, path)

private fun lookupFolderAt(
    folder: Int,
    name: Path,
): LookupFolder {
    val opened = openAt(folder, name.toOsString(), TRAVERSAL_OPEN, 0)
    if (opened < 0) throw errnoFailure(about = name)
    return DescriptorLookupFolder(opened)
}

/** A [LookupFolder] open as [descriptor]. */
@OptIn(ExperimentalForeignApi::class)
private class DescriptorLookupFolder(
    private val descriptor: Int,
) : LookupFolder {
    override fun ownInfo(name: Path): FileInfo = memScoped {
        val info = alloc<stat>()
        if (statusAt(descriptor, name.toOsString(), info.ptr) != 0) throw errnoFailure(about = name)
        info.toFileInfo()
    }

    override fun readLink(name: Path): OsString = readLinkIn(descriptor, name.toOsString(), about = name)

    override fun open(name: Path): LookupFolder = lookupFolderAt(descriptor, name)

    override fun close() {
        val _ = close(descriptor)
    }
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
