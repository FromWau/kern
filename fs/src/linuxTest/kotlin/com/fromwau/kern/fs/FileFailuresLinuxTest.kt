package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.io.IOException
import platform.posix.EACCES
import platform.posix.EDQUOT
import platform.posix.ELOOP
import platform.posix.ENOENT
import platform.posix.ENOSPC
import platform.posix.EPERM
import platform.posix.EROFS
import platform.posix.ESPIPE
import platform.posix.EXDEV

@OptIn(InternalKernApi::class)
class FileFailuresLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `each errno kern types stands for its cause`() {
        assertEquals(SystemCause.Denied, SystemCause.ofErrno(EACCES))
        assertEquals(SystemCause.Denied, SystemCause.ofErrno(EPERM))
        assertEquals(SystemCause.NotFound, SystemCause.ofErrno(ENOENT))
        assertEquals(SystemCause.ReadOnly, SystemCause.ofErrno(EROFS))
        assertEquals(SystemCause.NoSpace, SystemCause.ofErrno(ENOSPC))
        assertEquals(SystemCause.NoSpace, SystemCause.ofErrno(EDQUOT))
        assertEquals(SystemCause.Loop, SystemCause.ofErrno(ELOOP))
    }

    @Test
    fun `an errno kern names no cause for is Other`() {
        assertEquals(SystemCause.Other, SystemCause.ofErrno(ESPIPE))
        assertEquals(SystemCause.Other, SystemCause.ofErrno(EXDEV))
    }

    @Test
    fun `a message alone gives no cause`() {
        assertEquals(SystemCause.Other, IOException("Permission denied").ioCause())
    }

    @Test
    fun `reading the info of a missing file throws why`() {
        val failure = assertFailsWith<OsCallFailure> { fileInfoAt(dir / "missing") }

        assertEquals(SystemCause.NotFound, failure.ioCause)
    }

    @Test
    fun `resolving a missing path throws a failure of cause Other from kotlinx-io`() {
        val failure = assertFailsWith<IOException> { realPath(dir / "missing") }

        assertEquals(SystemCause.Other, failure.ioCause())
    }

    @Test
    fun `reading the permissions of a file that cannot be looked up names that file`() {
        val missing = dir / "missing"

        val failure = assertFailsWith<OsCallFailure> { permissionBits(missing) }

        assertEquals(SystemCause.NotFound, failure.ioCause)
        assertEquals("$missing: No such file or directory", failure.message)
    }

    @Test
    fun `setting the permissions of a missing file fails for NotFound naming that file`() {
        val missing = dir / "missing"

        val failure = assertFailsWith<OsCallFailure> { setFilePermissions(missing, OWNER_READ_WRITE) }

        assertEquals(SystemCause.NotFound, failure.ioCause)
        assertEquals("$missing: No such file or directory", failure.message)
    }
}
