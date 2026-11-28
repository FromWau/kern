package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import com.fromwau.kern.fs.win32.kern_fs_lastError

/** The failure a Win32 call on [about] reported through the error [code] it left, led by that path. */
@OptIn(InternalKernApi::class)
internal fun windowsFailure(
    code: UInt,
    about: Path,
): OsCallFailure = OsCallFailure(IoCause.ofWindowsError(code), about, "windows error $code")

/**
 * The Win32 error the last call kern made through `win32.def` on this thread left, as `GetLastError` read it inside
 * that same native call; 0 when it succeeded.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun lastWindowsError(): UInt = kern_fs_lastError()

/** The cause the Win32 error [code] stands for, as every fs call that reports one types it. */
@InternalKernApi
public fun IoCause.Companion.ofWindowsError(code: UInt): IoCause =
    WindowsError.entries.firstOrNull { it.code == code }?.cause ?: IoCause.Other

/**
 * The Win32 errors kern types, each with its code and the cause it stands for, as the `errno` names in [Errno] do.
 * Sharing and lock violations, a folder that is not empty and a name too long or malformed stay [IoCause.Other], as
 * their `errno` counterparts do.
 */
internal enum class WindowsError(
    val code: UInt,
    val cause: IoCause,
) {
    ERROR_ACCESS_DENIED(5u, IoCause.Denied),
    ERROR_NETWORK_ACCESS_DENIED(65u, IoCause.Denied),
    ERROR_PRIVILEGE_NOT_HELD(1314u, IoCause.Denied),
    ERROR_FILE_NOT_FOUND(2u, IoCause.NotFound),
    ERROR_PATH_NOT_FOUND(3u, IoCause.NotFound),
    ERROR_INVALID_DRIVE(15u, IoCause.NotFound),
    ERROR_BAD_NETPATH(53u, IoCause.NotFound),
    ERROR_BAD_NET_NAME(67u, IoCause.NotFound),
    ERROR_WRITE_PROTECT(19u, IoCause.ReadOnly),
    ERROR_HANDLE_DISK_FULL(39u, IoCause.NoSpace),
    ERROR_DISK_FULL(112u, IoCause.NoSpace),
    ERROR_DISK_QUOTA_EXCEEDED(1295u, IoCause.NoSpace),
    ERROR_CANT_RESOLVE_FILENAME(1921u, IoCause.Loop),
}

// The C runtime's errno, which the posix calls kern makes on Windows set, is typed by the shared names alone.
internal actual fun platformErrnoValue(name: Errno): Int? = null
