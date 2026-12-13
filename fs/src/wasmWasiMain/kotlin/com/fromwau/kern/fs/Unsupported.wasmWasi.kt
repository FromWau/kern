package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import kotlinx.io.files.Path

// A host that pre-opened no folder leaves no path to reach; preopens that cannot be read are left to the call.
internal actual fun unsupportedHere(path: Path): FileError.Unsupported? = try {
    unsupportedFor(preopens, path)
} catch (_: OsCallFailure) {
    null
}

// Preview1 has no call to lock a file.
internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? =
    FileError.Unsupported(path, NativeUnavailable.Wasi)

// kotlinx-io's WASI file system picks the first pre-opened ancestor, not the one wasi-libc picks, so it is not used.
internal actual val kotlinxFollowsLinks: Boolean = false

internal actual val typeBeforeOpen: Boolean = true

internal actual fun String.isUnencodablePath(): Boolean = false

internal actual val renameReplacesAtomically: Boolean = true
