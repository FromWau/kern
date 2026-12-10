@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.wcstr
import platform.windows.CloseHandle
import platform.windows.CreateProcessW
import platform.windows.INFINITE
import platform.windows.PROCESS_INFORMATION
import platform.windows.STARTUPINFOW
import platform.windows.WaitForSingleObject
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class ProcessIdMingwTest {
    @Test
    fun `a process that exited with the code STILL_ACTIVE stands for is not running`() = memScoped {
        val startup = alloc<STARTUPINFOW> { cb = sizeOf<STARTUPINFOW>().toUInt() }
        val started = alloc<PROCESS_INFORMATION>()
        // CreateProcessW may write to the command line it is given, so it gets a copy of its own.
        val command = "cmd.exe /c exit 259".wcstr.getPointer(this)
        assertNotEquals(0, CreateProcessW(null, command, null, null, 0, 0u, null, null, startup.ptr, started.ptr))
        try {
            WaitForSingleObject(started.hProcess, INFINITE)

            // The handle held here keeps the exited process's id from going to another process.
            assertFalse(isProcessRunning(started.dwProcessId.toLong()))
        } finally {
            CloseHandle(started.hThread)
            CloseHandle(started.hProcess)
        }
    }
}
