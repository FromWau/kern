package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.hardLinkTo
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.io.buffered
import kotlinx.io.readString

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
        val relative = Path("tmp/${dir.parentOrNull()?.nameOrEmpty()}/${dir.nameOrEmpty()}/a.txt")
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
        assertEquals(names.toSet(), dir.list().assertSuccess().map { it.nameOrEmpty().toString() }.toSet())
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

    @Test
    fun `a file written executable may not be run since WASI runs no program`() {
        val file = dir / "tool"
        file.writeText("#!/bin/sh\n", executable = true).assertSuccess()

        assertEquals(Ok(false), file.mayExecute())
    }

    @Test
    fun `a modification time is kept to the second`() {
        val file = dir / "a.txt"
        val time = Instant.fromEpochSeconds(1_796_000_000, 123_456_789)
        file.writeText("x", modifiedAt = time).assertSuccess()
        assertEquals(time.epochSeconds, file.info().assertSuccess().modifiedAt.epochSeconds)
    }

    @Test
    fun `a time before 1970 is refused as invalid input`() {
        val file = dir / "a.txt"
        val error = file.writeText("x", modifiedAt = Instant.fromEpochSeconds(-1)).errorOrNull()
        assertIs<FileError.WriteFailed>(error)
        assertEquals(SystemCause.InvalidInput, error.cause)
    }

    @Test
    fun `a rename without replace onto a taken file is refused`() {
        val from = dir / "from.txt"
        val to = dir / "to.txt"
        from.writeRaw("from")
        to.writeRaw("to")
        assertEquals(NoReplaceRename.TargetTaken, renameNoReplace(from, to))
        assertEquals(Ok("to"), to.readText())
    }

    @Test
    fun `a rename without replace moves a file to a free name`() {
        val from = dir / "from.txt"
        val to = dir / "to.txt"
        from.writeRaw("from")
        assertEquals(NoReplaceRename.Renamed, renameNoReplace(from, to))
        assertEquals(Ok("from"), to.readText())
        assertEquals(Err(FileError.NotFound(from)), from.readText())
    }

    @Test
    fun `a folder rename without replace is Unavailable`() {
        val from = dir / "folder"
        from.createDirectories().assertSuccess()
        assertEquals(NoReplaceRename.Unavailable, renameNoReplace(from, dir / "other"))
    }

    @Test
    fun `chmod answers Unsupported as its cause`() {
        val file = dir / "a.txt"
        file.writeRaw("x")
        val error = assertIs<FileError.WriteFailed>(file.chmod(0b110_100_100).errorOrNull())
        assertEquals(SystemCause.Unsupported, error.cause)
    }

    @Test
    fun `an Atomic write of a new file lands by rename and reads back`() {
        val file = dir / "a.txt"
        assertEquals(WriteWay.Renamed, file.writeText("hello", WriteMode.Atomic).assertSuccess().way)
        assertEquals(Ok("hello"), file.readText())
        assertEquals(listOf(file), dir.list().assertSuccess().toList())
    }

    @Test
    fun `withLock answers Unsupported Wasi`() {
        val file = dir / "a.lock"
        assertEquals(Err(FileError.Unsupported(file, NativeUnavailable.Wasi)), file.withLock {})
    }

    @Test
    fun `the OS lock fails as Unsupported Wasi`() {
        val outcome = assertIs<OsLock.Failed>(tryOsLock(dir / "a.lock"))
        assertEquals(NativeUnavailable.Wasi, assertIs<NativeUnavailableFailure>(outcome.failure).why)
    }

    @Test
    fun `no process counts as running`() {
        assertFalse(isProcessRunning(1))
    }

    @Test
    fun `sleepMillis waits at least the time asked`() {
        val start = TimeSource.Monotonic.markNow()
        assertTrue(sleepMillis(50))
        assertTrue(start.elapsedNow() >= 50.milliseconds, "woke after ${start.elapsedNow()}")
    }

    @Test
    fun `a line goes to standard error`() {
        printToStandardError("kern WASI test: a line on standard error")
    }

    @Test
    fun `two appends through one open read back in order`() {
        val file = dir / "app.log"
        file.openAppend().assertSuccess().use { log ->
            log.appendLine("one").assertSuccess()
            log.appendLine("two").assertSuccess()
        }
        assertEquals(Ok("one\ntwo\n"), file.readText())
    }

    @Test
    fun `a second open appends after what the first wrote`() {
        val file = dir / "app.log"
        file.writeRaw("start\n")
        file.openAppend().assertSuccess().use { it.appendLine("one").assertSuccess() }
        file.openAppend().assertSuccess().use { it.appendLine("two").assertSuccess() }
        assertEquals(Ok("start\none\ntwo\n"), file.readText())
    }

    @Test
    fun `an old name already gone after the link counts as renamed`() {
        val from = dir / "from.txt"
        val to = dir / "to.txt"
        from.writeRaw("from")
        val renamed = linkThenUnlink(from, to) { throw wasiFailure(it, Errno.ENOENT.wasi) }
        assertEquals(NoReplaceRename.Renamed, renamed)
        assertEquals(Ok("from"), to.readText())
    }

    @Test
    fun `an old name that will not go takes the new link back`() {
        val from = dir / "from.txt"
        val to = dir / "to.txt"
        from.writeRaw("from")
        val renamed = linkThenUnlink(from, to) { throw wasiFailure(it, Errno.EACCES.wasi) }
        val failure = assertIs<OsCallFailure>(assertIs<NoReplaceRename.Failed>(renamed).failure)
        assertEquals(SystemCause.Denied, failure.ioCause)
        assertEquals(Ok("from"), from.readText())
        assertEquals(Err(FileError.NotFound(to)), to.readText())
    }

    @Test
    fun `a folder sync fails on neither runtime though wasmtime cannot sync a folder`() {
        assertNull(syncDirectory(dir))
        assertNull(syncDirectory(Path("/tmp")))
    }

    @Test
    fun `a file has an identity with its link count and counts as this user's`() {
        val file = dir / "a.txt"
        file.writeRaw("x")
        assertEquals(FileIdentity(linkCount = 1, ownedByCurrentUser = true), fileIdentity(file))
        (dir / "b.txt").hardLinkTo(file).assertSuccess()
        assertEquals(FileIdentity(linkCount = 2, ownedByCurrentUser = true), fileIdentity(file))
    }

    @Test
    fun `nothing there has no identity`() {
        assertNull(fileIdentity(dir / "missing"))
    }

    @Test
    fun `a plain read by path goes through the preopens`() {
        val file = dir / "a.txt"
        file.writeRaw("hello")
        assertEquals("hello", fileCalls.source(file).buffered().use { it.readString() })
        val failure = assertFailsWith<OsCallFailure> { fileCalls.source(Path("/proc/sys/fs/lease-break-time")) }
        assertEquals(SystemCause.NotFound, failure.ioCause)
    }

    @Test
    fun `a link to a name not in UTF-8 reads back by its bytes`() {
        if (onlyUtf8NamesHere) return println(ONLY_UTF8_NAMES)
        oddNames().forEachIndexed { index, name ->
            val link = dir / "link$index"
            assertEquals(Ok(Unit), link.createSymlink(Path(name)))
            assertContentEquals(name.encodedBytes(), readLinkTarget(link).encodedBytes())
        }
    }
}
