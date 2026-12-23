@file:OptIn(UnsafeWasmMemoryApi::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi

// Preview1 has no owner, group or attribute call, so there is nothing to copy, as on Windows.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = true

// Preview1 has no owner a rename could lose, so every file counts as this user's.
internal actual fun fileIdentity(path: Path): FileIdentity? = try {
    FileIdentity(linkCount = statAt(path, follow = true).nlink, ownedByCurrentUser = true)
} catch (_: OsCallFailure) {
    null
}

@InternalKernApi
internal actual fun fileKeyAt(path: Path): FileKey? = statAt(path, follow = true).fileKey()

public actual fun fileKeyOrNull(path: Path): FileKey? = try {
    fileKeyAt(path)
} catch (_: OsCallFailure) {
    null
}

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}

internal actual fun syncDirectory(directory: Path): Exception? {
    val fd = try {
        openAt(directory, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
    } catch (e: OsCallFailure) {
        return e
    }
    val errno = fdSync(fd)
    closeQuietly(fd)
    return if (folderSyncDone(errno)) null else wasiFailure(directory, errno)
}

/** Whether a folder's `fd_sync` answering [errno] leaves nothing to report: synced, or one this runtime cannot sync. */
internal fun folderSyncDone(errno: Int): Boolean =
    // wasmtime's preview1 fd_sync takes only a file's descriptor; Node's on Windows answers EPERM for a folder.
    errno == SUCCESS || errno == Errno.EBADF.wasi || errno == Errno.EPERM.wasi

internal actual fun renameOver(
    from: Path,
    to: Path,
): Unit = fileCalls.move(from, to)
