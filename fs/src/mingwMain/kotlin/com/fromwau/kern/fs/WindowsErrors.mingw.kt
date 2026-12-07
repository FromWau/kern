package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import com.fromwau.kern.fs.win32.kern_fs_lastError

/** The failure a Win32 call on [about] reported through the error [code] it left, led by that path. */
@OptIn(InternalKernApi::class)
internal fun windowsFailure(
    code: UInt,
    about: Path,
): OsCallFailure = OsCallFailure(SystemCause.ofWindowsError(code), about, "windows error $code")

/**
 * The Win32 error the last call kern made through `win32.def` on this thread left, as `GetLastError` read it inside
 * that same native call; 0 when it succeeded.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun lastWindowsError(): UInt = kern_fs_lastError()

/** The cause the Win32 error [code] stands for, as every fs call that reports one types it. */
@InternalKernApi
public fun SystemCause.Companion.ofWindowsError(code: UInt): SystemCause =
    WindowsError.entries.firstOrNull { it.code == code }?.cause ?: SystemCause.Other

/**
 * The Win32 errors kern types, each with its code and the cause it stands for, as the `errno` names in [Errno] do.
 * Sharing and lock violations, a folder that is not empty and a name too long or malformed stay [SystemCause.Other], as
 * their `errno` counterparts do.
 */
internal enum class WindowsError(
    val code: UInt,
    val cause: SystemCause,
) {
    ERROR_ACCESS_DENIED(5u, SystemCause.Denied),
    ERROR_NETWORK_ACCESS_DENIED(65u, SystemCause.Denied),
    ERROR_PRIVILEGE_NOT_HELD(1314u, SystemCause.Denied),
    ERROR_FILE_NOT_FOUND(2u, SystemCause.NotFound),
    ERROR_PATH_NOT_FOUND(3u, SystemCause.NotFound),
    ERROR_INVALID_DRIVE(15u, SystemCause.NotFound),
    ERROR_BAD_NETPATH(53u, SystemCause.NotFound),
    ERROR_BAD_NET_NAME(67u, SystemCause.NotFound),
    ERROR_WRITE_PROTECT(19u, SystemCause.ReadOnly),
    ERROR_HANDLE_DISK_FULL(39u, SystemCause.NoSpace),
    ERROR_DISK_FULL(112u, SystemCause.NoSpace),
    ERROR_DISK_QUOTA_EXCEEDED(1295u, SystemCause.NoSpace),
    ERROR_CANT_RESOLVE_FILENAME(1921u, SystemCause.Loop),
}

