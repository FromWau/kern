package com.fromwau.kern.fs

import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

/**
 * A folder a walk holds open for one step, while it looks up the entries it listed there, so a folder swapped for a
 * link or a link pointed elsewhere meanwhile does not send those lookups to another folder.
 */
internal interface WalkFolder : AutoCloseable {
    /** What is at [entry], a path in this folder, itself, a link there described as the link. */
    fun ownInfo(entry: Path): Result<FileInfo, FileError.LookupError>
}

/** What [openWalkFolder] found at a folder's real path. */
internal sealed interface WalkHold {
    data class Held(val folder: WalkFolder) : WalkHold

    /** No folder reached without a link is there by now. */
    data object Moved : WalkHold

    /** This platform holds no folder, or this one could not be opened: the walk looks its entries up by path. */
    data object ByPath : WalkHold
}

/** The folder at [real], a real path, opened without following a link where this platform can hold one. */
internal expect fun openWalkFolder(real: Path): WalkHold
