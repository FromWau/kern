package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import com.fromwau.kern.path.Path
import platform.windows.ERROR_INVALID_NAME
import com.fromwau.kern.fs.win32.kern_fs_lastError

/** The failure a Win32 call on [about] reported through the error [code] it left, led by that path. */
@OptIn(InternalKernApi::class)
internal fun windowsFailure(
    code: UInt,
    about: Path,
): OsCallFailure = OsCallFailure(windowsCause(code, about), about, "windows error $code")

/**
 * The cause of the error [code] a Win32 call on [about] left. `ERROR_INVALID_NAME` on a name with a trailing separator
 * is [SystemCause.NotFound]: Windows answers it there for a name that is not a folder (MS-FSA 2.1.5.1), where POSIX
 * answers `ENOTDIR`. Any other code, and that one on any other name, is what [SystemCause.ofWindowsError] says.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun windowsCause(
    code: UInt,
    about: Path,
): SystemCause =
    if (code == ERROR_INVALID_NAME.convert<UInt>() && about.hasTrailingSeparator) {
        SystemCause.NotFound
    } else {
        SystemCause.ofWindowsError(code)
    }

/**
 * The Win32 error the last call kern made through `win32.def` on this thread left, as `GetLastError` read it inside
 * that same native call; 0 when it succeeded.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun lastWindowsError(): UInt = kern_fs_lastError()
