package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

// java.nio types no cause for a rename Linux refuses as busy, so a refusal it leaves untyped is asked of the C library,
// whose second try renames or answers why not, typed by its errno.
internal actual fun renameOver(
    from: Path,
    to: Path,
) {
    try {
        SystemFileSystem.atomicMove(from, to)
    } catch (e: Exception) {
        if (e.platformCause() != SystemCause.Other) throw e
        val calls = FfmFiles.here ?: throw e
        calls.rename(from, to)?.let { throw it }
    }
}

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = FfmFiles.calls().openSource(path, followLinks, streams)
