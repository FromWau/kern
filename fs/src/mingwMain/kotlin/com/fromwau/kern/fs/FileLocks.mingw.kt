package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import platform.posix.memset
import platform.windows.ERROR_INVALID_FUNCTION
import platform.windows.ERROR_INVALID_PARAMETER
import platform.windows.ERROR_LOCK_VIOLATION
import platform.windows.ERROR_NOT_SUPPORTED
import platform.windows.GENERIC_READ
import platform.windows.GENERIC_WRITE
import platform.windows.LOCKFILE_EXCLUSIVE_LOCK
import platform.windows.LOCKFILE_FAIL_IMMEDIATELY
import platform.windows.OPEN_ALWAYS
import platform.windows.OVERLAPPED
import platform.windows.Sleep
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_LockFileEx as LockFileEx
import com.fromwau.kern.fs.win32.kern_fs_UnlockFileEx as UnlockFileEx

// The whole possible range, so the lock covers a file of any length.
private const val WHOLE_FILE: UInt = 0xFFFFFFFFu

/**
 * `LockFileEx` with `LOCKFILE_EXCLUSIVE_LOCK`, which is the mandatory, process-wide lock Windows offers, so a
 * second holder is refused rather than passing through.
 *
 * `LOCKFILE_FAIL_IMMEDIATELY`, one try, as the other actuals do: the caller retries within its own bound.
 * Windows names no holder, so [FileError.LockBusy] carries no pid. A Windows file has no POSIX mode, so [permissions]
 * and [newMode] are ignored. A link is followed whatever [target] says, as [openFileSink] follows it.
 */
@OptIn(ExperimentalForeignApi::class)
internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock {
    // Shared for delete too, since the lock file is deleted while it is still held.
    val handle = openHandle(lockFile, GENERIC_READ.convert<UInt>() or GENERIC_WRITE.convert<UInt>(), OPEN_ALWAYS)
        ?: return OsLock.NotOpened(windowsFailure(lastWindowsError(), lockFile))

    val flags = LOCKFILE_EXCLUSIVE_LOCK.convert<UInt>() or LOCKFILE_FAIL_IMMEDIATELY.convert<UInt>()
    val code = fromOffsetZero { LockFileEx(handle, flags, 0u, WHOLE_FILE, WHOLE_FILE, it) }
    if (code == 0u) {
        return OsLock.Held(key = handle.fileKey(), deleted = { handle.deleted() == true }) {
            // Windows lets go of a lock left at close only when it gets to it, so a next holder could still be refused.
            val unlocked = fromOffsetZero { UnlockFileEx(handle, 0u, WHOLE_FILE, WHOLE_FILE, it) }
            if (CloseHandle(handle) == 0) throw windowsFailure(lastWindowsError(), lockFile)
            if (unlocked != 0u) throw windowsFailure(unlocked, lockFile)
        }
    }
    CloseHandle(handle)
    return if (code == ERROR_LOCK_VIOLATION.convert<UInt>()) {
        OsLock.Busy(holderPid = null)
    } else {
        OsLock.Failed(windowsFailure(code, lockFile))
    }
}

/** Runs [call] with a range starting at offset zero, answering 0 when it succeeds, else the error it left. */
@OptIn(ExperimentalForeignApi::class)
private fun fromOffsetZero(call: (CPointer<OVERLAPPED>) -> Int): UInt = memScoped {
    val range = alloc<OVERLAPPED>()
    // The lock calls read the whole structure, and only a zeroed one names offset zero.
    memset(range.ptr, 0, sizeOf<OVERLAPPED>().convert())
    if (call(range.ptr) != 0) 0u else lastWindowsError()
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun sleepMillis(millis: Long): Boolean {
    Sleep(millis.convert())
    return true
}

// No access rights: reading a file's identity needs none.
@OptIn(ExperimentalForeignApi::class)
public actual fun fileKeyOrNull(path: Path): FileKey? {
    val handle = openExisting(path, access = 0u) ?: return null
    val key = handle.fileKey()
    CloseHandle(handle)
    return key
}

/** What Windows answers for a file system that numbers no files. */
@OptIn(ExperimentalForeignApi::class)
private val NO_FILE_ID = listOf(ERROR_INVALID_FUNCTION, ERROR_NOT_SUPPORTED, ERROR_INVALID_PARAMETER)
    .map { it.convert<UInt>() }

@OptIn(ExperimentalForeignApi::class)
internal actual fun fileKeyAt(path: Path): FileKey? {
    val handle = openExisting(path, access = 0u) ?: throw windowsFailure(lastWindowsError(), path)
    try {
        val key = handle.fileKey()
        val error = lastWindowsError()
        return if (key != null || error in NO_FILE_ID) key else throw windowsFailure(error, path)
    } finally {
        CloseHandle(handle)
    }
}
