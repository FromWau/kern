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
