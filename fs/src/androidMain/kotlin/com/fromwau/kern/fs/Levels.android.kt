package com.fromwau.kern.fs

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
