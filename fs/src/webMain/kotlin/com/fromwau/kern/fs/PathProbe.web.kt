package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import kotlinx.io.files.Path

// Off Node nothing can be looked up, which a probe says as a denial rather than as nothing there.
internal actual fun probePath(path: Path): PathProbe = try {
    probeByInfo { fileInfoAt(path) }
} catch (e: NativeUnavailableFailure) {
    PathProbe.Denied(e)
}

internal actual val kotlinxFollowsLinks: Boolean = true

// Read before the gate, so it calls no Node. On a Windows host a look at a named pipe connects to it as a client.
internal actual val typeBeforeOpen: Boolean = hostOs != HostOs.Windows

// Node spells every path in UTF-8, and refusedName turns away a lone surrogate first; read before the gate, too.
internal actual fun String.isUnencodablePath(): Boolean = false
