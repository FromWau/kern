package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

// The JVM runs fs on Linux alone, where the unix view is always there.
internal actual fun permissionBits(path: Path): Int? = nioPermissionBits(path.toNio())

// Windows has no execute bit, so there any file may run as far as kern can say, and its extension decides.
internal actual fun mayExecuteAt(path: Path): Boolean = !hasPosixView || nioMayExecute(path.toNio())

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    nioSetPermissions(path.toNio(), bits)
}

// Without the unix view, as on Windows, a file has no group id to keep.
internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = !hasUnixView || nioCopyGroup(from.toNio(), to.toNio())
