package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.windows.SetLastError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import com.fromwau.kern.fs.win32.kern_fs_DeleteFileW as DeleteFileW

@OptIn(ExperimentalForeignApi::class, InternalKernApi::class)
class WindowsErrorsMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `each Win32 error kern types stands for its cause`() {
        val expected = mapOf(
            5u to SystemCause.Denied,
            65u to SystemCause.Denied,
            1314u to SystemCause.Denied,
            2u to SystemCause.NotFound,
            3u to SystemCause.NotFound,
            15u to SystemCause.NotFound,
            53u to SystemCause.NotFound,
            67u to SystemCause.NotFound,
            19u to SystemCause.ReadOnly,
            39u to SystemCause.NoSpace,
            112u to SystemCause.NoSpace,
            1295u to SystemCause.NoSpace,
            1921u to SystemCause.Loop,
        )
        assertEquals(expected, expected.mapValues { (code, _) -> SystemCause.ofWindowsError(code) })
    }

    @Test
    fun `a Win32 error with no cause of its own is Other`() {
        val untyped = listOf(0u, 21u, 32u, 33u, 123u, 145u, 161u, 183u, 206u, 267u)
        assertEquals(untyped.map { SystemCause.Other }, untyped.map { SystemCause.ofWindowsError(it) })
    }

    // Kotlin/Native's runtime may set the thread's last error between a call's return and the next Kotlin line.
    @Test
    fun `a failed call keeps its error when the thread's last error changes after it`() {
        assertEquals(0, DeleteFileW((dir / "missing" / "file").windowsName()))
        SetLastError(0u)
        assertEquals(3u, lastWindowsError())
    }
}
