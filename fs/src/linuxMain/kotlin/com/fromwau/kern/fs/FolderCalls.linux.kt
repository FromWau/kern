@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cName
import com.fromwau.kern.path.cPath
import com.fromwau.kern.path.fromSystemBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import platform.linux.SYS_faccessat
import platform.linux.SYS_fchownat
import platform.linux.SYS_mkdirat
import platform.linux.SYS_openat
import platform.linux.SYS_readlinkat
import platform.linux.SYS_renameat2
import platform.linux.SYS_symlinkat
import platform.linux.SYS_unlinkat
import platform.linux.fstatfs
import platform.linux.statfs
import platform.posix.EACCES
import platform.posix.ENOENT
import platform.posix.ENOSYS
import platform.posix.ENOTDIR
import platform.posix.EPERM
import platform.posix.O_CLOEXEC
import platform.posix.O_DIRECTORY
import platform.posix.O_NOFOLLOW
import platform.posix.PATH_MAX
import platform.posix.close
import platform.posix.errno
import platform.posix.fstat
import platform.posix.stat
import platform.posix.syscall

internal actual val WORKING_DIRECTORY: Int = -100

internal actual fun openAt(
    folder: Int,
    name: OsString,
    flags: Int,
    mode: Int,
): Int = memScoped {
    val cName = cName(name)
    retryingInterrupted { syscall(SYS_openat.toLong(), folder.toLong(), cName, flags.toLong(), mode.toLong()).toInt() }
}

// faccessat2 came with Linux 5.8, the same number on x86_64 and aarch64, and is the one that takes AT_EACCESS. An older
// kernel has only faccessat, which asks as the real user, the effective one everywhere but in a setuid program. A
// container's seccomp filter that predates faccessat2 refuses it with EPERM rather than ENOSYS.
private const val SYS_FACCESSAT2 = 439L
private const val AT_EACCESS = 0x200L

internal actual fun accessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped {
    val cName = cName(name)
    val asked = syscall(SYS_FACCESSAT2, folder.toLong(), cName, mode.toLong(), AT_EACCESS).toInt()
    if (asked == 0 || errno != ENOSYS && errno != EPERM) return@memScoped asked
    syscall(SYS_faccessat.toLong(), folder.toLong(), cName, mode.toLong()).toInt()
}

internal actual fun realUserAccessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped { syscall(SYS_faccessat.toLong(), folder.toLong(), cName(name), mode.toLong()).toInt() }

// statfs's f_type for every FUSE file system.
private const val FUSE_SUPER_MAGIC = 0x65735546L

internal actual fun isOnFuse(
    folder: Int,
    path: Path,
): Boolean = memScoped {
    val info = alloc<statfs>()
    val looked = if (folder == WORKING_DIRECTORY) statfs(cPath(path), info.ptr) else fstatfs(folder, info.ptr)
    looked == 0 && info.f_type == FUSE_SUPER_MAGIC
}

internal actual fun statusAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int = statusByOpen(folder, name, O_NOFOLLOW, into)

internal actual fun statusThroughAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int = statusByOpen(folder, name, 0, into)

// fstat of an O_PATH open, which stays on a link: calling newfstatat directly would tie kern to one struct stat layout.
private fun statusByOpen(
    folder: Int,
    name: OsString,
    noFollow: Int,
    into: CPointer<stat>,
): Int {
    val opened = openAt(folder, name, O_PATH or noFollow or O_CLOEXEC, 0)
    if (opened < 0) return -1
    val looked = fstat(opened, into)
    close(opened)
    return looked
}

internal actual fun makeFolderAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int = memScoped { syscall(SYS_mkdirat.toLong(), folder.toLong(), cName(name), mode.toLong()).toInt() }

internal actual fun removeAt(
    folder: Int,
    name: OsString,
    isFolder: Boolean,
): Int = memScoped {
    val flags = if (isFolder) AT_REMOVEDIR else 0L
    syscall(SYS_unlinkat.toLong(), folder.toLong(), cName(name), flags).toInt()
}

// renameat2 with no flags, since some Linux architectures, such as RISC-V, have no renameat call.
internal actual fun renameAt(
    fromFolder: Int,
    from: OsString,
    toFolder: Int,
    to: OsString,
): Int = memScoped {
    syscall(SYS_renameat2.toLong(), fromFolder.toLong(), cName(from), toFolder.toLong(), cName(to), 0L).toInt()
}

internal actual fun symlinkAt(
    target: Path,
    folder: Int,
    name: OsString,
): Int = memScoped { syscall(SYS_symlinkat.toLong(), cPath(target), folder.toLong(), cName(name)).toInt() }

internal actual fun readLinkAt(
    folder: Int,
    name: OsString,
    buffer: CPointer<ByteVar>,
    size: Int,
): Int = memScoped {
    syscall(SYS_readlinkat.toLong(), folder.toLong(), cName(name), buffer, size.toLong()).toInt()
}

internal actual fun changeGroupAt(
    folder: Int,
    name: OsString,
    group: UInt,
): Int = memScoped {
    syscall(SYS_fchownat.toLong(), folder.toLong(), cName(name), UNCHANGED_ID, group.toLong(), AT_SYMLINK_NOFOLLOW)
        .toInt()
}

// Linux's values, which the headers above leave out with the calls that take them.
internal const val O_PATH = 0x200000
private const val AT_REMOVEDIR = 0x200L
private const val AT_SYMLINK_NOFOLLOW = 0x100L

/** The id `fchownat` takes as "leave this one as it is", -1 as an unsigned 32-bit id. */
private const val UNCHANGED_ID = 0xFFFFFFFFL

// O_PATH holds the folder without reading it, so one its owner may enter but not list is held too.
internal actual val TRAVERSAL_OPEN: Int = O_PATH or O_DIRECTORY or O_NOFOLLOW or O_CLOEXEC

internal actual val SEARCH_OPEN: Int = TRAVERSAL_OPEN

// An O_PATH descriptor refuses getdents and fsync.
internal actual val TRAVERSAL_READS: Boolean = false

// The link in /proc reopens the folder itself, which asks only for read permission on it, where a lookup of "." in it
// asks to search it too. Without /proc, or with it refused, "." is the only way left; it answers the folder's own
// refusal as /proc would.
internal actual fun reopenReadable(folder: Int): Int {
    val reopened = openAt(WORKING_DIRECTORY, OsString("/proc/self/fd/$folder"), READABLE_OPEN, 0)
    if (reopened >= 0 || errno !in procUnreadable) return reopened
    return openAt(folder, CURRENT_DIR, READABLE_OPEN, 0)
}

/** The errnos with which an open through /proc/self/fd fails because /proc is missing or refused. */
private val procUnreadable = setOf(ENOENT, ENOTDIR, EACCES, EPERM)

internal actual fun placeOfDescriptor(descriptor: Int): Path? = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    val length = readLinkAt(WORKING_DIRECTORY, OsString("/proc/self/fd/$descriptor"), buffer, PATH_MAX)
    if (length !in 1..<PATH_MAX) return@memScoped null
    Path(OsString.fromSystemBytes(buffer.readBytes(length))).takeIf { it.isAbsolute }
}
