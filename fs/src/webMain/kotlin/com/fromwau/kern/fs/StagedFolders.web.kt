@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

// Node's fs has no rename that refuses a taken target, so it is the system's own through node:ffi, where there is one.
internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename {
    val renamed = systemRenameNoReplace(from, to)
    return if (renamed == NoReplaceRename.Unavailable) linkAndUnlink(from, to) else renamed
}

/** The system's rename that refuses a taken target, [NoReplaceRename.Unavailable] where there is none to call. */
private fun systemRenameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename {
    nodeWindowsHere()?.let { windows ->
        return when (val code = windows.renameNoReplace(windowsNameOf(from, windows), windowsNameOf(to, windows))) {
            0 -> NoReplaceRename.Renamed
            ERROR_ALREADY_EXISTS, ERROR_FILE_EXISTS -> NoReplaceRename.TargetTaken
            else -> NoReplaceRename.Failed(windowsFailure(code, about = from))
        }
    }
    val renames = nodeLibcOrNull?.renames ?: return NoReplaceRename.Unavailable
    val errno = renames.renameNoReplace(from.toNodeBuffer(), to.toNodeBuffer())
    return if (errno == 0) NoReplaceRename.Renamed else noReplaceFailure(errno) { errnoFailure(from, errno) }
}

/**
 * [renameNoReplace] of a file, linked to its new name and unlinked from the old one: a folder cannot be hard linked,
 * and a link at the old name is one macOS's `link()` would follow.
 */
private fun linkAndUnlink(
    from: Path,
    to: Path,
): NoReplaceRename {
    val type = try {
        nodeCall(from) { nodeFs.lstatSync(from.toNodeBuffer(), bigintStats) }.fileType()
    } catch (e: OsCallFailure) {
        return NoReplaceRename.Failed(e)
    }
    if (type == FileType.Directory || type == FileType.Symlink) return NoReplaceRename.Unavailable
    try {
        nodeFs.linkSync(from.toNodeBuffer(), to.toNodeBuffer())
    } catch (e: JsException) {
        val failure = e.asNodeFailure(from) ?: throw e
        return when (e.nodeErrorOrNull()?.code) {
            "EEXIST" -> NoReplaceRename.TargetTaken
            in NO_HARD_LINKS -> NoReplaceRename.Unavailable
            else -> NoReplaceRename.Failed(failure)
        }
    }
    return try {
        nodeFs.unlinkSync(from.toNodeBuffer())
        NoReplaceRename.Renamed
    } catch (e: JsException) {
        val failure = e.asNodeFailure(from) ?: throw e
        // An old name already gone means something else took it away: the rename is done.
        if (e.nodeErrorOrNull()?.code == "ENOENT") return NoReplaceRename.Renamed
        // Leaving both names would be a copy, which no rename is.
        val _ = failureOrNull { nodeCall(to) { nodeFs.unlinkSync(to.toNodeBuffer()) } }
        NoReplaceRename.Failed(failure)
    }
}

// What link() answers where the file system has no hard links, or none across what it holds, as vfat, exFAT and some
// FUSE file systems have; the writer then takes its check-then-rename fallback.
private val NO_HARD_LINKS = setOf("EPERM", "EMLINK", "EXDEV", "ENOTSUP", "EOPNOTSUPP", "ENOSYS")
