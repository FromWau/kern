package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi

internal actual fun permissionBits(path: Path): Int? =
    FfmFiles.calls().posix.statusOf(path, followLinks = true).mode and PERMISSION_BITS

internal actual fun mayExecuteAt(path: Path): Boolean {
    val calls = FfmFiles.calls().posix
    return calls.reaching(path, followLast = true) { folder, name -> calls.mayExecuteAt(folder, name) } == 0
}

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    failureOf { failureOrNull(setPermissionsOf(path, bits), about = path) }?.let { throw it }
}

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean {
    val calls = FfmFiles.calls().posix
    val wanted = calls.lookUp(from, followLinks = true).orNull() ?: return false
    val there = calls.lookUp(to, followLinks = true).orNull() ?: return false
    // Asked only when the groups differ: a file system without groups, such as FAT, refuses any chown.
    return there.group == wanted.group || calls.changeGroupOf(to, wanted.group) == 0
}
