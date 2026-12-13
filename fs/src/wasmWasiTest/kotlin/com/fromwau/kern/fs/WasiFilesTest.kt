package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.io.files.Path

class WasiFilesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `the preopen itself is a folder that lists`() {
        val preopen = Path("/tmp")
        assertEquals(FileType.Directory, preopen.info().assertSuccess().type)
        assertTrue(preopen.list().assertSuccess().isNotEmpty())
    }

    @Test
    fun `a relative path under tmp reaches the preopen`() {
        (dir / "a.txt").writeRaw("hello")
        val relative = Path("tmp/${dir.parent?.name}/${dir.name}/a.txt")
        assertEquals(Ok("hello"), relative.readText())
    }

    @Test
    fun `a relative path under no preopen is NotFound`() {
        val path = Path("notes/a.txt")
        assertEquals(Err(FileError.NotFound(path)), path.readText())
    }

    @Test
    fun `dot dot out of the preopen reaches no host file`() {
        val error = Path("/tmp/../etc/passwd").readText().errorOrNull()
        assertTrue(error is FileError.Inaccessible || error is FileError.NotFound, "was $error")
    }

    @Test
    fun `a folder of 300 long names lists them all`() {
        val names = (0 until 300).map { "${it.toString().padStart(3, '0')}${"n".repeat(97)}" }
        names.forEach { (dir / it).writeRaw("x") }
        assertEquals(names.toSet(), dir.list().assertSuccess().map { it.name }.toSet())
    }

    @Test
    fun `a new file has no permission bits`() {
        val file = dir / "a.txt"
        file.writeRaw("x")
        assertEquals(Ok(null), file.permissions())
    }

    @Test
    fun `setFilePermissions answers Unsupported Wasi`() {
        val file = dir / "a.txt"
        file.writeRaw("x")
        val error = file.chmod(0b110_100_100).errorOrNull()
        assertIs<FileError.WriteFailed>(error)
        val failure = assertIs<NativeUnavailableFailure>(error.exception)
        assertEquals(NativeUnavailable.Wasi, failure.why)
    }
}
