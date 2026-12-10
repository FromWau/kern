package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun probePath(path: Path): PathProbe {
    val calls = try {
        FfmFiles.calls()
    } catch (e: NativeUnavailableFailure) {
        return PathProbe.Denied(e)
    }
    // Nothing can be at a name the file system's encoding cannot spell.
    if (path.toString().isUnencodablePath()) return PathProbe.Absent
    return probeByInfo { calls.infoAt(path, followLinks = true) }
}
