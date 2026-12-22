@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cName
import com.fromwau.kern.path.cPath
import com.fromwau.kern.path.fromSystemBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import platform.posix.AT_EACCESS
import platform.posix.AT_FDCWD
import platform.posix.AT_REMOVEDIR
import platform.posix.AT_SYMLINK_NOFOLLOW
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_NOFOLLOW
import platform.posix.O_RDONLY
import platform.posix.PATH_MAX
import platform.posix.faccessat
import platform.posix.fchownat
import platform.posix.fcntl
import platform.posix.fstatat
import platform.posix.mkdirat
import platform.posix.readlinkat
import platform.posix.renameat
import platform.posix.stat
import platform.posix.symlinkat
import platform.posix.unlinkat

internal actual val WORKING_DIRECTORY: Int = AT_FDCWD

// Whether macFUSE answers access checks as Linux FUSE does is not verified, so Apple asks as on any file system.
internal actual fun isOnFuse(
    folder: Int,
    path: Path,
): Boolean = false

internal actual fun accessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped { faccessat(folder, cName(name), mode, AT_EACCESS) }

internal actual fun realUserAccessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped { faccessat(folder, cName(name), mode, 0) }

internal actual fun statusAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int = memScoped { fstatat(folder, cName(name), into, AT_SYMLINK_NOFOLLOW) }

internal actual fun statusThroughAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int = memScoped { fstatat(folder, cName(name), into, 0) }

internal actual fun makeFolderAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped { mkdirat(folder, cName(name), mode.convert()) }

internal actual fun removeAt(
    folder: Int,
    name: OsString,
    isFolder: Boolean,
): Int = memScoped { unlinkat(folder, cName(name), if (isFolder) AT_REMOVEDIR else 0) }

internal actual fun renameAt(
    fromFolder: Int,
    from: OsString,
    toFolder: Int,
    to: OsString,
): Int = memScoped { renameat(fromFolder, cName(from), toFolder, cName(to)) }

internal actual fun symlinkAt(
    target: Path,
    folder: Int,
    name: OsString,
): Int = memScoped { symlinkat(cPath(target), folder, cName(name)) }

internal actual fun readLinkAt(
    folder: Int,
    name: OsString,
    buffer: CPointer<ByteVar>,
    size: Int,
): Int = memScoped { readlinkat(folder, cName(name), buffer, size.convert()).convert() }

internal actual fun changeGroupAt(
    folder: Int,
    name: OsString,
    group: UInt,
): Int = memScoped { fchownat(folder, cName(name), UInt.MAX_VALUE, group, AT_SYMLINK_NOFOLLOW) }

// Apple has no O_PATH, so the folder is held readable, as Rust's std holds it there.
internal actual val TRAVERSAL_OPEN: Int = O_RDONLY or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

// Systems before macOS 13 and iOS 16 pass over the bit, and open the folder for reading.
internal actual val SEARCH_OPEN: Int = O_EXEC or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

/** Darwin's `O_EXEC`, which makes `O_SEARCH` with `O_DIRECTORY`; Kotlin/Native's bindings leave it out. */
private const val O_EXEC = 0x40000000

internal actual val TRAVERSAL_READS: Boolean = true

internal actual fun reopenReadable(folder: Int): Int = openAt(folder, CURRENT_DIR, READABLE_OPEN, 0)

internal actual fun placeOfDescriptor(descriptor: Int): Path? = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    // Without firmlinks, so a place is the names above it joined, below /System/Volumes/Data too. F_GETPATH never
    // stands in for a path too long this way: its shorter /Users/... is not below the root's /System/Volumes/Data/...
    if (fcntl(descriptor, F_GETPATH_NOFIRMLINK, buffer) == -1) return@memScoped null
    Path(OsString.fromSystemBytes(buffer.bytesToNul())).takeIf { it.isAbsolute }
}

/** Darwin's `F_GETPATH_NOFIRMLINK`, there since macOS 10.15, which Kotlin/Native's bindings leave out. */
private const val F_GETPATH_NOFIRMLINK = 102
