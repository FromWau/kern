package com.fromwau.kern.fs

import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.entry

internal actual fun openLevel(path: Path): Level = openLevel(path, procFoldersHere)

/**
 * [openLevel]. Without `/proc`, as [procHere] says, there is no way to name an entry of an open folder, so each is
 * reached by its path.
 */
internal fun openLevel(
    path: Path,
    procHere: Boolean,
): Level {
    if (!procHere) return openPathLevel(path)
    return ProcLevel(heldAtOnce(path) ?: heldNameByName(path), path)
}

/** The folder at [path], held by one open, or null where the system does not say that it is there without a link. */
private fun heldAtOnce(path: Path): HeldDescriptor? {
    val held = try {
        holdDescriptor(path, about = path)
    } catch (_: Exception) {
        return null
    }
    val place = try {
        Path(readLinkTarget(held.link))
    } catch (_: Exception) {
        null
    }
    if (place == path) return held
    held.close()
    return null
}

/** The folder at [path], each folder on the way opened in the one above it, so no link is on the way. */
private fun heldNameByName(path: Path): HeldDescriptor =
    path.steps().fold(holdDescriptor(path.root(), about = path)) { folder, name ->
        folder.use { holdDescriptor(it.link.entry(name), about = path) }
    }

/**
 * How a held folder is opened: never through a link at its name, and never handed to a child process. Android's
 * OsConstants has no O_DIRECTORY at any API level, so every flag comes from [OpenFlag].
 */
internal val FOLDER_OPEN: Int
    get() = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit

/** How [holdFile] opens a file: for its place alone, so it takes no permission on the file and reads nothing of it. */
internal fun fileHoldFlags(followLinks: Boolean): Int {
    val flags = OpenFlag.PATH.bit or OpenFlag.CLOEXEC.bit
    return if (followLinks) flags else flags or OpenFlag.NOFOLLOW.bit
}

/** How [pinFolder] opens a folder: as Rust's `Dir::open_for_traversal` does on Linux, which needs no read permission. */
internal val PIN_OPEN: Int
    get() = OpenFlag.PATH.bit or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit
