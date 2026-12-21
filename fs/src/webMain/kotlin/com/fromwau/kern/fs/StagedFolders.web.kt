@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

// Node has no rename that refuses a taken target, so a file is linked to its new name and unlinked from the old one;
// a folder cannot be hard linked, and a link at the old name is one macOS's link() would follow.
internal actual fun renameNoReplace(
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
