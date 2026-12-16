package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path

// Preview1 has no rename that refuses a taken target, so a file is linked to its new name and unlinked from the old
// one. A folder, which cannot be hard linked, or a link, as hard-linking one is unverified on macOS and Windows hosts,
// is renamed over the target instead.
internal actual fun renameNoReplace(
    from: Path,
    to: Path,
): NoReplaceRename = linkThenUnlink(from, to, unlinkOld = ::removeEntry)

/** [renameNoReplace] by a hard link at [to], then [unlinkOld] of [from], which a test replaces to make it fail. */
internal fun linkThenUnlink(
    from: Path,
    to: Path,
    unlinkOld: (Path) -> Unit,
): NoReplaceRename {
    val type = try {
        statAt(from, follow = false).fileType()
    } catch (e: OsCallFailure) {
        return NoReplaceRename.Failed(e)
    }
    if (type == FileType.Directory || type == FileType.Symlink) return NoReplaceRename.Unavailable
    createHardLink(path = to, target = from)?.let { failure ->
        val errno = (failure as? OsCallFailure)?.errno
        return when (errno) {
            Errno.EEXIST.wasi -> NoReplaceRename.TargetTaken
            in NO_HARD_LINKS -> NoReplaceRename.Unavailable
            // The call names [to]; a failed rename names the file it could not move.
            else -> NoReplaceRename.Failed(if (errno == null) failure else wasiFailure(from, errno))
        }
    }
    return try {
        unlinkOld(from)
        NoReplaceRename.Renamed
    } catch (e: OsCallFailure) {
        // An old name already gone means something else took it away: the rename is done.
        if (e.errno == Errno.ENOENT.wasi) return NoReplaceRename.Renamed
        // Leaving both names would be a copy, which no rename is.
        try {
            removeEntry(to)
        } catch (_: OsCallFailure) {
            // The failure that left the old name is the one worth reporting.
        }
        NoReplaceRename.Failed(e)
    }
}

// What path_link answers where the file system has no hard links, or none across what it holds, as vfat, exFAT and some
// FUSE file systems have; the writer then takes its check-then-rename fallback.
private val NO_HARD_LINKS = listOf(
    Errno.EPERM,
    Errno.EMLINK,
    Errno.EXDEV,
    Errno.ENOTSUP,
    Errno.ENOSYS,
).map { it.wasi }
