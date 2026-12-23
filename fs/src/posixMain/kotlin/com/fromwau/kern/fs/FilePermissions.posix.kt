package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.X_OK
import platform.posix.access
import platform.posix.chown
import platform.posix.stat

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal actual fun permissionBits(path: Path): Int? = memScoped {
    val info = alloc<stat>()
    if (statusFollowed(path, info) != 0) throw errnoFailure(about = path)
    // The permission bits alone: the rest of a mode says what kind of file it is, which a copy already is.
    info.st_mode.toInt() and PERMISSION_BITS
}

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    if (setPermissionBits(path, bits) != 0) throw errnoFailure(about = path)
}

/**
 * `chmod` on [path], answering 0 or -1 as it does.
 *
 * Declared per target although every target has the call: a mode is a different width on each, so the
 * commonized posix package this shared code compiles against does not carry `chmod` at all.
 */
internal expect fun setPermissionBits(
    path: Path,
    bits: Int,
): Int

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = memScoped {
    val source = alloc<stat>()
    val copy = alloc<stat>()
    if (stat(cPath(from), source.ptr) != 0 || stat(cPath(to), copy.ptr) != 0) return@memScoped false
    // Asked only when the groups differ: a file system without groups, such as FAT, refuses any chown.
    source.st_gid == copy.st_gid || chown(cPath(to), UInt.MAX_VALUE, source.st_gid) == 0
}

internal actual fun restrictToOwner(path: Path) = setFilePermissions(path, OWNER_ONLY_FOLDER)

@OptIn(ExperimentalForeignApi::class)
internal actual fun mayExecuteAt(path: Path): Boolean = reaching(
    path,
    followLast = true,
    direct = { memScoped { access(cPath(path), X_OK) } },
    held = { folder, name -> realUserAccessAt(folder, name, X_OK) },
) == 0
