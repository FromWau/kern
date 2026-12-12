@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.ERROR_ACCESS_DENIED
import platform.windows.FALSE
import platform.windows.GetCurrentProcessId
import platform.windows.SYNCHRONIZE
import platform.windows.WAIT_OBJECT_0
import platform.windows.WaitForSingleObject
import com.fromwau.kern.fs.win32.kern_fs_CloseHandle as CloseHandle
import com.fromwau.kern.fs.win32.kern_fs_OpenProcess as OpenProcess

public actual fun currentProcessIdOrNull(): Long? = GetCurrentProcessId().toLong()

// An exited process opens while any handle to it is still open, so whether it is signalled decides: its exit code
// cannot, since a process may exit with STILL_ACTIVE's 259. One this user may not open, or wait on, is there.
internal actual fun isProcessRunning(pid: Long): Boolean {
    if (pid > UInt.MAX_VALUE.toLong()) return false
    val process = OpenProcess(SYNCHRONIZE.toUInt(), FALSE, pid.toUInt())
        ?: return lastWindowsError() == ERROR_ACCESS_DENIED.toUInt()
    return try {
        WaitForSingleObject(process, 0u) != WAIT_OBJECT_0
    } finally {
        CloseHandle(process)
    }
}
