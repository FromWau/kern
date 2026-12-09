package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.SetLastError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import com.fromwau.kern.fs.win32.kern_fs_DeleteFileW as DeleteFileW

@OptIn(ExperimentalForeignApi::class)
class WindowsErrorsMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    // Kotlin/Native's runtime may set the thread's last error between a call's return and the next Kotlin line.
    @Test
    fun `a failed call keeps its error when the thread's last error changes after it`() {
        assertEquals(0, DeleteFileW((dir / "missing" / "file").windowsName()))
        SetLastError(0u)
        assertEquals(3u, lastWindowsError())
    }
}
