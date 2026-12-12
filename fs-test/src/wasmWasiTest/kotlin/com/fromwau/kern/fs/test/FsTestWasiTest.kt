package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.io.files.Path

class FsTestWasiTest {
    private val path = Path("/tmp/kern-wasi/a")
    private val unsupported = Err(FileError.Unsupported(path, NativeUnavailable.Wasi))

    @Test
    fun `the helpers that make or change files answer Unsupported Wasi`() {
        assertEquals(unsupported, path.hardLinkTo(Path("/tmp/kern-wasi/b")))
        assertEquals(unsupported, path.mkfifo())
        assertEquals(unsupported, path.chmod(0b110_000_000))
        assertEquals(unsupported, path.setModifiedAt(Instant.fromEpochSeconds(0)))
        assertEquals(unsupported, path.symlinkTo(Path("b")))
    }
}
