package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WasiCallsTest {
    private val preopen = Path("/tmp")

    @Test
    fun `a folder opened with the folder rights is a directory`() {
        val fd = openAt(preopen, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
        try {
            assertEquals(FileType.Directory, statOf(fd, preopen).fileType())
        } finally {
            closeFd(fd, preopen)
        }
        assertEquals(FileType.Directory, statAt(preopen, follow = false).fileType())
    }

    /** wasmtime's preview1 `fd_sync` takes only a file's descriptor, though its WASI 0.2 sync takes a folder's. */
    @Test
    fun `fd_sync of a folder works on Node and answers EBADF on wasmtime`() {
        val fd = openAt(preopen, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
        val errno = try {
            fdSync(fd)
        } finally {
            closeFd(fd, preopen)
        }
        assertEquals(if (wasiRuntime == WasiRuntime.Node) 0 else Errno.EBADF.wasi, errno)
    }

    @Test
    fun `a failed call keeps its errno and cause`() {
        val missing = Path("/tmp/kern-wasi-missing/a.txt")
        val failure = assertFailsWith<OsCallFailure> { statAt(missing, follow = true) }
        assertEquals(SystemCause.NotFound to Errno.ENOENT.wasi, failure.ioCause to failure.errno)
        assertEquals("$missing: ENOENT", failure.message)
    }
}
