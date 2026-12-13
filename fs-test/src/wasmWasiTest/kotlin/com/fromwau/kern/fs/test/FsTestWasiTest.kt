package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.FileType
import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.div
import com.fromwau.kern.fs.info
import com.fromwau.kern.fs.readText
import com.fromwau.kern.fs.writeText
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class FsTestWasiTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    @Test
    fun `hardLinkTo links on WASI`() {
        val file = dir / "a.txt"
        val link = dir / "b.txt"
        file.writeText("one").assertSuccess()
        link.hardLinkTo(file).assertSuccess()
        assertEquals(2, link.info().assertSuccess().links)
        assertEquals(Ok("one"), link.readText())
    }

    @Test
    fun `hardLinkTo onto a taken name is AlreadyExists`() {
        val file = dir / "a.txt"
        file.writeText("one").assertSuccess()
        assertEquals(Err(FileError.AlreadyExists(file, FileType.Regular)), file.hardLinkTo(file))
    }

    @Test
    fun `hardLinkTo a missing file is WriteFailed with the cause NotFound`() {
        val error = (dir / "b.txt").hardLinkTo(dir / "missing").assertError<FileError.WriteFailed>()
        assertEquals(SystemCause.NotFound, error.cause)
    }

    @Test
    fun `mkfifo and chmod fail with the cause Unsupported as Node without mkfifo does`() {
        val file = dir / "a.txt"
        file.writeText("one").assertSuccess()
        assertEquals(SystemCause.Unsupported, (dir / "fifo").mkfifo().assertError<FileError.WriteFailed>().cause)
        assertEquals(SystemCause.Unsupported, file.chmod(0b110_000_000).assertError<FileError.WriteFailed>().cause)
    }

    @Test
    fun `setModifiedAt keeps the time to the second on Node and whole on wasmtime`() {
        val file = dir / "a.txt"
        file.writeText("one").assertSuccess()

        file.setModifiedAt(Instant.parse("2001-02-03T04:05:06.123456Z")).assertSuccess()

        val kept = if (wasiRuntime == WasiRuntime.Node) "2001-02-03T04:05:06Z" else "2001-02-03T04:05:06.123456Z"
        assertEquals(Instant.parse(kept), file.info().assertSuccess().modifiedAt)
    }
}
