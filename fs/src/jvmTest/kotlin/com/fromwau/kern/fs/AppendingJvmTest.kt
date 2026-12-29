package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue

class AppendingJvmTest {
    private val dir = newTempDir()
    private val file = dir / "app.log"
    private val rotated = dir / "app.log.1"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `an append to a name not in UTF-8 writes that file and no other`() {
        assumeFalse(onlyUtf8NamesHere, ONLY_UTF8_NAMES)
        val name = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x2E, 0x6C, 0x6F, 0x67)
        val file = dir / OsString.fromEncodedBytesOrNull(name)!!
        val opened = openAppendFile(file, permissions = null, newMode = NEW_FILE_MODE).assertSuccess()

        opened.append("x".encodeToByteArray()).assertSuccess()
        assertEquals(Ok(0x78.toByte()), opened.lastByte())
        opened.finish().assertSuccess()

        assertEquals(Ok(listOf(file)), dir.list())
        assertEquals(Ok("x"), file.readText())
    }

    @Test
    fun `a file whose other hard link remains is moved rather than deleted`() {
        val opened = file.openAppend().assertSuccess()
        val _ = rotated.rawHardLinkTo(file)

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(AppendState.Moved), opened.state())
        opened.close()
    }

    @Test
    fun `onReopen is told a deleted log was Deleted`() {
        val states = mutableListOf<AppendState>()
        val log = file.openAppend(Reopen.WhenMoved(onReopen = { _, state -> states += state })).assertSuccess()

        Files.delete(Paths.get(file.toString()))
        log.append("x".encodeToByteArray()).assertSuccess()
        log.close()

        assertEquals(listOf(AppendState.Deleted), states)
    }

    @Test
    fun `onReopen is told a moved log was Moved`() {
        val states = mutableListOf<AppendState>()
        val log = file.openAppend(Reopen.WhenMoved(onReopen = { _, state -> states += state })).assertSuccess()

        moveOpenFile()
        log.append("x".encodeToByteArray()).assertSuccess()
        log.close()

        assertEquals(listOf(AppendState.Moved), states)
    }

    @Test
    fun `a moved file is Moved`() {
        val opened = file.openAppend().assertSuccess()
        val before = opened.state()

        moveOpenFile()
        val after = opened.state()
        opened.close()

        assertEquals(Ok(AppendState.Same), before)
        assertEquals(Ok(AppendState.Moved), after)
    }

    @Test
    fun `a new file at the path does not make a moved one Same`() {
        val opened = file.openAppend().assertSuccess()

        moveOpenFile()
        File(file.toString()).writeText("")
        val state = opened.state()
        opened.close()

        assertEquals(Ok(AppendState.Moved), state)
    }

    @Test
    fun `a deleted file is Deleted`() {
        val opened = file.openAppend().assertSuccess()

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(AppendState.Deleted), opened.state())
        opened.close()
    }

    @Test
    fun `the last byte of a deleted file is read from the open file`() {
        val opened = file.openAppend().assertSuccess()
        assertEquals(Ok(Unit), opened.append("line\n".encodeToByteArray()))

        Files.delete(Paths.get(file.toString()))
        val last = opened.lastByte()
        opened.close()

        assertEquals(Ok('\n'.code.toByte()), last)
    }

    @Test
    fun `the last byte of a huge file is read without reading the rest`() {
        // Sparse, so it costs no disk, but reading it through would take far longer than the limit below.
        RandomAccessFile(file.toString(), "rw").use { it.setLength(256L shl 30) }
        val opened = file.openAppend().assertSuccess()

        (val last = value, val took = duration) = measureTimedValue { opened.lastByte() }
        opened.close()

        assertEquals(Ok(0.toByte()), last)
        assertTrue(took < 1.seconds, "reading the last byte took $took")
    }

    @Test
    fun `an append file keeps no descriptor once it is closed twice`() {
        val opened = file.openAppend().assertSuccess()
        assertEquals(1, descriptorsOn(file).size, "open")
        opened.close()
        // Has the numbers the closed file had, which a second close must leave alone.
        val others = List(4) { Files.newByteChannel(Paths.get(file.toString())) }
        opened.close()
        opened.finish().assertError<FileError.Closed>()
        others.forEach {
            it.size()
            it.close()
        }
        val finished = file.openAppend().assertSuccess()
        finished.finish().assertSuccess()
        finished.close()

        assertEquals(emptyList(), descriptorsOn(file), "still open")
    }

    @Test
    fun `a file this process may only write is appended to and its last byte is Inaccessible`() {
        File(file.toString()).writeText("torn")
        Files.setPosixFilePermissions(Paths.get(file.toString()), PosixFilePermissions.fromString("-w-------"))
        assumeTrue(!Files.isReadable(Paths.get(file.toString())), "this user reads files without read permission")
        val opened = file.openAppend().assertSuccess()

        val appended = opened.append("\n".encodeToByteArray())
        val last = opened.lastByte()
        opened.close()

        assertEquals(Ok(Unit), appended)
        assertEquals(SystemCause.Denied, last.assertError<FileError.Inaccessible>().cause)
    }

    @Test
    fun `appending to a file no one may open is WriteFailed for Denied`() {
        File(file.toString()).writeText("kept")
        Files.setPosixFilePermissions(Paths.get(file.toString()), PosixFilePermissions.fromString("---------"))
        assumeTrue(!Files.isWritable(Paths.get(file.toString())), "this user writes files without write permission")

        val failure = file.openAppend().assertError<FileError.WriteFailed>()

        assertEquals(SystemCause.Denied, failure.cause)
        assertIs<OsCallFailure>(failure.exception)
    }

    @Test
    fun `a device is not a file to append to`() {
        assumeTrue(File("/dev/null").exists(), "no /dev/null")

        val error = Path("/dev/null").openAppend().assertError<FileError.NotRegularFile>()

        assertEquals(FileType.CharacterDevice, error.type)
    }

    @Test
    fun `the state of a file whose folder may not be searched is Inaccessible as Denied`() {
        val folder = dir / "logs"
        val opened = (folder / "app.log").openAppend().assertSuccess()
        val nio = Paths.get(folder.toString())
        Files.setPosixFilePermissions(nio, emptySet())
        try {
            assumeFalse(canLookUp(folder / "app.log"), "this user looks up paths in folders it may not search")

            val failure = opened.state().assertError<FileError.Inaccessible>()

            assertEquals(folder / "app.log", failure.path)
            assertEquals(SystemCause.Denied, failure.cause)
        } finally {
            Files.setPosixFilePermissions(nio, PosixFilePermissions.fromString("rwx------"))
            opened.close()
        }
    }

    /** This process's descriptors open on [file], found by its device and inode, since macOS has no `/proc`. */
    private fun descriptorsOn(file: Path): List<Int> {
        val calls = FfmFiles.calls().posix
        val key = calls.statusOf(file, followLinks = false).key
        return (0..<MOST_DESCRIPTORS).filter { calls.statusOf(it).orNull()?.key == key }
    }

    /** Moves [file] to [rotated] while it is open, skipping the test where the platform refuses, as Windows does. */
    private fun moveOpenFile() {
        val moved = try {
            Files.move(Paths.get(file.toString()), Paths.get(rotated.toString()), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: java.io.IOException) {
            false
        }
        assumeTrue(moved, "an open file cannot be moved on this platform")
    }

    private companion object {
        /** Past every number this process has open, as a new descriptor takes the lowest one free. */
        const val MOST_DESCRIPTORS = 10_240
    }
}
