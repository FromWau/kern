package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.Path

class FsTestWasiTest {
    private val path = Path("/tmp/kern-wasi/a")
    private val unsupported = Err(FileError.Unsupported(path, NativeUnavailable.Wasi))

    @Test
    fun `the hard link and FIFO helpers answer Unsupported Wasi`() {
        assertEquals(unsupported, path.hardLinkTo(Path("/tmp/kern-wasi/b")))
        assertEquals(unsupported, path.mkfifo())
    }
}
