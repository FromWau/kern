package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun probePath(path: Path): PathProbe {
    val calls = try {
        FfmFiles.calls()
    } catch (e: NativeUnavailableFailure) {
        return PathProbe.Denied(e)
    }
    return probeByInfo { calls.posix.infoAt(path, followLinks = true) }
}
