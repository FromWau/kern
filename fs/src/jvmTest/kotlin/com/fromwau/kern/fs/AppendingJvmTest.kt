package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.AccessDeniedException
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
        assumeTrue(hasDescriptors(), "no /proc or /dev/fd to read the open file's link count through")
        val opened = file.openAppend().assertSuccess()
        val _ = rotated.rawHardLinkTo(file)

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(AppendState.Moved), opened.state())
        opened.close()
    }

    @Test
    fun `onReopen is told a deleted log was Deleted where its descriptor shows the open file`() {
        assumeTrue(hasDescriptors(), "no /proc or /dev/fd to read the open file's link count through")
        val states = mutableListOf<AppendState>()
        val log = file.openAppend(Reopen.WhenMoved(onReopen = { _, state -> states += state })).assertSuccess()

        Files.delete(Paths.get(file.toString()))
        log.append("x".encodeToByteArray()).assertSuccess()
        log.close()

        assertEquals(listOf(AppendState.Deleted), states)
    }

    @Test
    fun `onReopen is told a moved log was Moved where its descriptor shows the open file`() {
        assumeTrue(hasDescriptors(), "no /proc or /dev/fd to read the open file's link count through")
        val states = mutableListOf<AppendState>()
        val log = file.openAppend(Reopen.WhenMoved(onReopen = { _, state -> states += state })).assertSuccess()

        moveOpenFile()
        log.append("x".encodeToByteArray()).assertSuccess()
        log.close()

        assertEquals(listOf(AppendState.Moved), states)
    }

    @Test
    fun `a moved file is Moved where its descriptor shows the open file and Unknown elsewhere`() {
        val opened = file.openAppend().assertSuccess()
        val before = opened.state()

        moveOpenFile()
        val after = opened.state()
        opened.close()

        assertEquals(Ok(AppendState.Same), before)
        assertEquals(Ok(if (hasDescriptors()) AppendState.Moved else AppendState.Unknown), after)
    }

    @Test
    fun `a new file at the path does not make a moved one Same`() {
        val opened = file.openAppend().assertSuccess()

        moveOpenFile()
        File(file.toString()).writeText("")
        val state = opened.state()
        opened.close()

        assertEquals(Ok(if (hasDescriptors()) AppendState.Moved else AppendState.Unknown), state)
    }

    @Test
    fun `a deleted file is Deleted where its descriptor shows the open file and Unknown elsewhere`() {
        val opened = file.openAppend().assertSuccess()

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(if (hasDescriptors()) AppendState.Deleted else AppendState.Unknown), opened.state())
        opened.close()
    }

    @Test
    fun `a deleted file is Deleted through dev fd where there is no proc`() {
        assumeTrue(File("/dev/fd").isDirectory, "no /dev/fd to read the open file's link count through")
        val noProc = Paths.get(dir.toString(), "no-proc")
        val opened = openAppendFile(file, permissions = null, procFolder = noProc, onOpened = {}).assertSuccess()

        Files.delete(Paths.get(file.toString()))

        assertEquals(Ok(AppendState.Deleted), opened.state())
        opened.close()
    }

    @Test
    fun `the last byte of a deleted file is read from the open file`() {
        assumeTrue(hasProc(), "no /proc to reach the open file through")
        val opened = file.openAppend().assertSuccess()
        assertEquals(Ok(Unit), opened.append("line\n".encodeToByteArray()))

        Files.delete(Paths.get(file.toString()))
        val last = opened.lastByte()
        opened.close()

        assertEquals(Ok('\n'.code.toByte()), last)
    }

    @Test
    fun `a file rotated while it is being opened is not the one kept open`() {
        File(file.toString()).writeText("old\n")
        var rotate = true
        val opened = openAppendFile(file, permissions = null) {
            if (rotate) {
                rotate = false
                Files.move(Paths.get(file.toString()), Paths.get(rotated.toString()), StandardCopyOption.ATOMIC_MOVE)
                File(file.toString()).writeText("")
            }
        }.assertSuccess()

        assertEquals(Ok(Unit), opened.append("new\n".encodeToByteArray()))
        opened.close()

        assertEquals("new\n", File(file.toString()).readText())
        assertEquals("old\n", File(rotated.toString()).readText())
    }

    @Test
    fun `another user's log rotated between its look and its open is opened again`() {
        file.writeRaw("old\n")
        var rotate = true
        val steps = OpenSteps(
            onHeld = {
                if (rotate) {
                    rotate = false
                    fileCalls.move(file, rotated)
                    file.writeRaw("")
                }
            },
            isMine = { false },
        )

        val opened = openAppendFile(file, permissions = null, steps = steps, onOpened = {}).assertSuccess()
        opened.append("new\n".encodeToByteArray()).assertSuccess()
        opened.close()

        assertEquals("new\n", file.readRaw())
        assertEquals("old\n", rotated.readRaw())
    }

    @Test
    fun `a file deleted while it is being opened leaks no handle`() {
        assumeTrue(hasProc(), "no /proc/self/fd to read open files in")
        File(file.toString()).writeText("")
        var delete = true

        val opened = openAppendFile(file, permissions = null) {
            if (delete) {
                delete = false
                Files.delete(Paths.get(file.toString()))
            }
        }.assertSuccess()
        assertEquals(Ok(Unit), opened.append("after\n".encodeToByteArray()))
        opened.close()

        assertEquals(emptyList(), heldOpenAtOrBelow(file), "still open")
        assertEquals("after\n", File(file.toString()).readText())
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
    fun `an open file's state and last byte look at no descriptor but its own`() {
        assumeTrue(hasProc(), "no /proc to hold the file through")
        val looks = mutableListOf<String>()
        testBeforeDescriptorLook.set { link -> looks.add(Files.readSymbolicLink(link).toString()) }
        try {
            val log = file.openAppend(Reopen.WhenMoved()).assertSuccess()
            for (round in 0..2) {
                log.append("$round\n".encodeToByteArray()).assertSuccess()
                assertEquals(Ok('\n'.code.toByte()), log.lastByte())
                assertEquals(Ok(AppendState.Same), log.state())
                if (round == 0) moveOpenFile() else Files.delete(Paths.get(file.toString()))
                log.state().assertSuccess()
            }
            log.close()
        } finally {
            testBeforeDescriptorLook.set(null)
        }

        assertEquals(emptyList(), looks.filterNot { it.startsWith("$file") }.distinct())
    }

    @Test
    fun `an append file keeps no descriptor once it is closed twice or could not be opened`() {
        assumeTrue(hasProc(), "no /proc/self/fd to read open files in")
        val opened = file.openAppend().assertSuccess()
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
        val _ = openAppendFile(file, permissions = null) { throw java.io.IOException("refused") }
            .assertError<FileError.WriteFailed>()

        assertEquals(emptyList(), heldOpenAtOrBelow(file), "still open")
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
        assertIs<AccessDeniedException>(failure.exception)
    }

    @Test
    fun `a file replaced at every open is WriteFailed for Other saying so`() {
        File(file.toString()).writeText("")
        var replaced = 0
        val failure = openAppendFile(file, permissions = null) {
            Files.move(Paths.get(file.toString()), Paths.get("$file.${replaced++}"))
            File(file.toString()).writeText("")
        }.assertError<FileError.WriteFailed>()

        assertEquals(SystemCause.Other, failure.cause)
        assertEquals("replaced while it was being opened", failure.exception?.message)
    }

    @Test
    fun `a device is not a file to append to`() {
        assumeTrue(File("/dev/null").exists(), "no /dev/null")

        val error = Path("/dev/null").openAppend().assertError<FileError.NotRegularFile>()

        assertEquals(FileType.CharacterDevice, error.type)
    }

    /** Moves [file] to [rotated] while it is open, skipping the test where the platform refuses, as Windows does. */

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

    private fun moveOpenFile() {
        val moved = try {
            Files.move(Paths.get(file.toString()), Paths.get(rotated.toString()), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (_: java.io.IOException) {
            false
        }
        assumeTrue(moved, "an open file cannot be moved on this platform")
    }

    private fun hasProc(): Boolean = File("/proc/self/fd").isDirectory

    private fun hasDescriptors(): Boolean = hasProc() || File("/dev/fd").isDirectory
}
