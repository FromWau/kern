package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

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

/**
 * What is at this entry of a held folder itself, read there by [lookUp], which throws why it could not. An entry whose
 * path reaches [PATH_MAX_BYTES] is looked up by that path instead, so one the system cannot name by path fails as its
 * lookup by path does.
 */
internal inline fun Path.ownInfoInHeld(lookUp: (name: OsString) -> FileInfo): Result<FileInfo, FileError.LookupError> {
    if (encodedBytes().size >= PATH_MAX_BYTES) return SystemLookups.ownInfo(this)
    refusedPath()?.let { return it }
    return try {
        Ok(lookUp(nameOrEmpty()))
    } catch (e: Exception) {
        inaccessibleUnlessGone(e)
    }
}

/** The limit on a path handed to the system, its NUL counted, in bytes, where a walk holds folders. */
internal val PATH_MAX_BYTES: Int = if (hostOs is HostOs.Apple) 1024 else 4096
