package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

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

    @Test
    fun `a move to a name ending in a separator where a file is answers ENOTDIR`() {
        val failure = notAFolderNamed(Path("/tmp/d"), Path("/tmp/x/")) { FileType.Regular }

        assertEquals(Errno.ENOTDIR.wasi, assertNotNull(failure).errno)
        assertEquals(SystemCause.NotFound, failure.ioCause)
    }

    @Test
    fun `a move to a name ending in a separator goes ahead where a folder or nothing is`() {
        assertNull(notAFolderNamed(Path("/tmp/d"), Path("/tmp/x/")) { FileType.Directory })
        assertNull(notAFolderNamed(Path("/tmp/d"), Path("/tmp/x/")) { null })
    }

    @Test
    fun `a move to a name without a trailing separator looks nothing up`() {
        assertNull(notAFolderNamed(Path("/tmp/d"), Path("/tmp/x")) { error("looked up $it") })
    }

    /**
     * wasmtime's preview1 `fd_sync` takes only a file's descriptor, though its WASI 0.2 sync takes a folder's; Node's
     * on Windows answers EPERM, as FlushFileBuffers refuses a folder's handle.
     */
    @Test
    fun `fd_sync of a folder works on Node on POSIX hosts and answers EPERM on Windows and EBADF on wasmtime`() {
        val fd = openAt(preopen, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
        val errno = try {
            fdSync(fd)
        } finally {
            closeFd(fd, preopen)
        }
        val expected = when {
            wasiRuntime == WasiRuntime.Wasmtime -> Errno.EBADF.wasi
            testHostOs == HostOs.Windows -> Errno.EPERM.wasi
            else -> 0
        }
        assertEquals(expected, errno)
    }

    @Test
    fun `a folder sync answering EBADF or EPERM is a folder this host cannot sync, not a failure`() {
        assertEquals(true, folderSyncDone(SUCCESS))
        assertEquals(true, folderSyncDone(Errno.EBADF.wasi))
        assertEquals(true, folderSyncDone(Errno.EPERM.wasi))
        assertEquals(false, folderSyncDone(Errno.EIO.wasi))
    }

    /** Node's WASI layer, uvwasi, has no EILSEQ: APFS refusing such a name reaches the module as ENOSYS. */
    @Test
    fun `an ENOSYS at a path not in UTF-8 is the refusal of that name, InvalidName NotUtf8`() {
        val path = Path(assertNotNull(OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()))))
        val failure = wasiFailure(path, Errno.ENOSYS.wasi)

        assertEquals(FileError.InvalidName(path, NameProblem.NotUtf8), failure.notUtf8At(path))
        assertEquals("ENOSYS", failure.words)
    }

    @Test
    fun `an ENOSYS at a path in UTF-8 stays a call the runtime does not have`() {
        val path = Path("/tmp/caf\u00E9")
        val failure = wasiFailure(path, Errno.ENOSYS.wasi)

        assertEquals(null, failure.notUtf8At(path))
        assertEquals(SystemCause.Unsupported to Errno.ENOSYS.wasi, failure.ioCause to failure.errno)
    }

    @Test
    fun `a failed call keeps its errno and cause`() {
        val missing = Path("/tmp/kern-wasi-missing/a.txt")
        val failure = assertFailsWith<OsCallFailure> { statAt(missing, follow = true) }
        assertEquals(SystemCause.NotFound to Errno.ENOENT.wasi, failure.ioCause to failure.errno)
        assertEquals("$missing: ENOENT", failure.message)
    }
}
