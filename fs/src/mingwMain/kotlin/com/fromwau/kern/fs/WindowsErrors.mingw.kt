package com.fromwau.kern.fs

import com.fromwau.kern.fs.win32.kern_fs_lastError
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * The Win32 error the last call kern made through `win32.def` on this thread left, as `GetLastError` read it inside
 * that same native call; 0 when it succeeded.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun lastWindowsError(): UInt = kern_fs_lastError()
