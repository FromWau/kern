package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import org.junit.jupiter.api.Assumptions.assumeTrue
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlinx.io.buffered
import kotlinx.io.writeString

class FileOpensJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a folder opened for writing through kern's own open is NotRegularFile`() {
        val folder = dir / "folder"
        createDirectoriesRaw(folder)

        val failure = assertFailsWith<NotRegularFileFailure> { openFileSink(folder, append = false).close() }

        assertEquals(FileType.Directory, failure.type)
    }

    private fun reached(
        file: Path,
        use: OpenedFor,
        permissions: Int? = null,
        newMode: Int = NEW_FILE_MODE,
        onHeld: () -> Unit = {},
    ): Reached = openReached(file, followLinks = false, permissions, newMode, use, OpenSteps(onHeld = onHeld))

    private fun Reached.fillAndClose() {
        channel.use { it.write(ByteBuffer.wrap("new".encodeToByteArray())) }
        reach.close()
    }

    @Test
    fun `a file replaced once it is held is still the one written and given its mode`() {
        val file = dir / "file"
        for (use in listOf(OpenedFor.Writing, OpenedFor.WritingAtEnd, OpenedFor.Appending, OpenedFor.Locking)) {
            file.writeRaw("old")
            val away = dir / "away-$use"

            val opened = reached(file, use, permissions = 0b110_000_000) {
                fileCalls.move(file, away)
                file.writeRaw("other")
            }
            opened.fillAndClose()

            assertEquals("other", file.readRaw(), "$use")
            assertEquals(if (StandardOpenOption.APPEND in use.options) "oldnew" else "new", away.readRaw(), "$use")
            assertEquals(0b110_000_000, ownFileInfoAt(away).permissions?.bits, "$use")
            assertEquals(away.fileKey(), opened.key, "$use")
        }
    }

    @Test
    fun `another user's file moved away once it is held is not written`() {
        val file = dir / "file"
        val away = dir / "away"
        val swaps = listOf<Pair<String, () -> Unit>>(
            "nothing" to {},
            "another file" to { file.writeRaw("other") },
            "a link to it" to { file.createSymlink(away).assertSuccess() },
        )
        for (use in OpenedFor.entries - OpenedFor.Creating) {
            for ((val left = first, val putThere = second) in swaps) {
                if (ownFileTypeAt(file) != null) fileCalls.delete(file, mustExist = true)
                file.writeRaw("old")
                val steps = OpenSteps(
                    onHeld = {
                        fileCalls.move(file, away)
                        putThere()
                    },
                    isMine = { false },
                )

                assertFailsWith<IOException>("$use, $left") {
                    openReached(file, followLinks = false, permissions = null, NEW_FILE_MODE, use, steps).fillAndClose()
                }

                assertEquals("old", away.readRaw(), "$use, $left")
            }
        }
    }

    @Test
    fun `a link removed once it is held is one replaced meanwhile`() {
        assumeTrue(procFoldersHere, "nothing is held here")
        val link = dir / "link"
        link.createSymlink(Path("file")).assertSuccess()

        assertFailsWith<ReplacedMeanwhile> {
            reached(link, OpenedFor.Appending) { fileCalls.delete(link, mustExist = true) }.fillAndClose()
        }
    }

    @Test
    fun `another user's lock file replaced between its look and its open is opened again`() {
        val file = dir / "run.lock"
        file.writeRaw("")
        var replacements = 0
        fun lockReplacedAtMost(times: Int): OsLock {
            replacements = 0
            val steps = OpenSteps(
                onHeld = {
                    if (replacements < times) {
                        fileCalls.move(file, dir / "away-$times-${replacements++}")
                        file.writeRaw("")
                    }
                },
                isMine = { false },
            )
            return tryOsLock(file, permissions = null, NEW_FILE_MODE, followLinks = false, steps)
        }

        val once = assertIs<OsLock.Held>(lockReplacedAtMost(1))
        assertEquals(file.fileKey(), once.key)
        once.release()

        assertEquals(null, assertIs<OsLock.Busy>(lockReplacedAtMost(Int.MAX_VALUE)).holderPid)
    }

    @Test
    fun `another user's file still at its name is opened`() {
        for (use in OpenedFor.entries - OpenedFor.Creating) {
            val file = dir / "file-$use"
            file.writeRaw("old")

            val steps = OpenSteps(isMine = { false })
            openReached(file, followLinks = false, permissions = null, NEW_FILE_MODE, use, steps).fillAndClose()

            assertEquals(if (StandardOpenOption.APPEND in use.options) "oldnew" else "new", file.readRaw(), "$use")
        }
    }

    @Test
    fun `a link put where nothing was is followed by the system and not by kern`() {
        for (use in OpenedFor.entries - OpenedFor.Creating) {
            val file = dir / "file-$use"
            // The system makes no file at a name that ends in a slash, which kern's own lookup drops.
            val steps = OpenSteps(onMissing = { file.createSymlink(Path("target/")).assertSuccess() })

            assertFailsWith<IOException>("$use") {
                openReached(file, followLinks = true, permissions = null, NEW_FILE_MODE, use, steps).fillAndClose()
            }

            assertEquals(null, ownFileTypeAt(dir / "target"), "$use")
        }
    }

    @Test
    fun `a file another process made meanwhile is written though it may not be read`() {
        for (use in listOf(OpenedFor.Writing, OpenedFor.WritingAtEnd, OpenedFor.Appending)) {
            val file = dir / "file-$use"
            val steps = OpenSteps(
                onMissing = {
                    file.writeRaw("")
                    file.chmod(0b010_000_000).assertSuccess()
                },
            )

            openReached(file, followLinks = true, permissions = null, 0b010_000_000, use, steps).fillAndClose()

            assertEquals(3L, ownFileInfoAt(file).size, "$use")
        }
    }

    @Test
    fun `a new file replaced by a link to another one leaves that one as it was`() {
        val victim = dir / "victim"
        victim.writeRaw("kept")
        val before = ownFileInfoAt(victim)
        val replacements = listOf<(Path) -> Unit>(
            { it.createSymlink(victim).assertSuccess() },
            // The other file itself, which no open can tell by its type.
            { Files.createLink(it.toNio(), victim.toNio()) },
        )
        // Open here too, so that this process has it open proves nothing.
        FileChannel.open(victim.toNio(), StandardOpenOption.READ).use {
            for (replace in replacements) {
                for (use in OpenedFor.entries) {
                    val file = dir / "file"

                    reached(file, use, permissions = 0b111_000_000) {
                        fileCalls.delete(file, mustExist = true)
                        replace(file)
                    }.fillAndClose()

                    val after = ownFileInfoAt(victim)
                    assertEquals("kept", victim.readRaw(), "$use")
                    assertEquals(before.permissions to before.modifiedAt, after.permissions to after.modifiedAt, "$use")
                    fileCalls.delete(file, mustExist = true)
                }
            }
        }
    }

    @Test
    fun `a new file that cannot be opened is removed unless another process may use it by now`() {
        for (use in OpenedFor.entries) {
            val file = dir / "new-$use"

            assertFailsWith<IOException> { reached(file, use) { throw IOException("none left") } }

            val shared = use == OpenedFor.Appending || use == OpenedFor.Locking
            assertEquals(shared, followedExists(file), "$use")
        }
    }

    @Test
    fun `a file that cannot be opened stays when it was there or took the new one's name`() {
        val file = dir / "file"
        file.writeRaw("kept")
        assertFailsWith<IOException> { reached(file, OpenedFor.Writing) { throw IOException("none left") } }
        assertEquals("kept", file.readRaw())

        val new = dir / "new"
        assertFailsWith<IOException> {
            reached(new, OpenedFor.Writing) {
                fileCalls.delete(new, mustExist = true)
                new.writeRaw("other")
                throw IOException("none left")
            }
        }
        assertEquals("other", new.readRaw())
    }

    @Test
    fun `a new file its owner may not write is written and keeps the mode asked for`() {
        for (use in OpenedFor.entries) {
            for (mode in listOf(0, 0b100_000_000, 0b100_100_100)) {
                val given = dir / "given-$use-$mode"
                val asked = dir / "asked-$use-$mode"

                reached(given, use, permissions = mode).fillAndClose()
                reached(asked, use, newMode = mode).fillAndClose()

                for (file in listOf(given, asked)) {
                    assertEquals(mode, ownFileInfoAt(file).permissions?.bits, "$file")
                    assertEquals(3L, ownFileInfoAt(file).size, "$file")
                }
            }
        }
    }

    @Test
    fun `a write through a link that leads to nothing makes its target`() {
        (dir / "link").createSymlink(Path("target")).assertSuccess()

        openFileSink(dir / "link", append = false).buffered().use { it.writeString("new") }

        assertEquals("new", (dir / "target").readRaw())
        assertEquals(FileType.Symlink, ownFileTypeAt(dir / "link"))
    }

    @Test
    fun `a FIFO is refused without waiting for its reader`() {
        val fifo = dir / "fifo"
        fifo.mkfifo().assertSuccess()

        for (use in listOf(OpenedFor.Writing, OpenedFor.Appending)) {
            assertEquals(FileType.Fifo, assertFailsWith<NotRegularFileFailure> { reached(fifo, use) }.type)
        }
    }

    @Test
    fun `a refused open is what java says of it and names the path`() {
        val link = dir / "link"
        link.createSymlink(Path("file")).assertSuccess()
        val locked = dir / "locked"
        createDirectoriesRaw(locked)
        val denied = dir / "denied"
        denied.writeRaw("x")
        denied.chmod(0).assertSuccess()
        val creating = setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
        locked.chmod(0b101_000_000).assertSuccess()
        val long = dir / "x".repeat(300)
        try {
            for (path in listOf(link, denied, locked / "new", dir / "none" / "new", denied / "new", long)) {
                val java = runCatching { FileChannel.open(path.toNio(), creating).close() }.exceptionOrNull()

                val here = runCatching { reached(path, OpenedFor.Writing).fillAndClose() }.exceptionOrNull()

                assertEquals(java.toString(), here.toString())
            }
        } finally {
            locked.chmod(0b111_000_000).assertSuccess()
        }
    }

    @Test
    fun `a write looks at no descriptor but its own`() {
        val looks = mutableListOf<Any>()
        dir.chmod(0b111_000_000).assertSuccess()
        val writer = dir.privateWriter().assertSuccess()
        testBeforeDescriptorLook.set { link -> looks.add(link) }
        try {
            for (name in listOf("new", "new")) {
                for (inPlace in listOf(true, false)) writer.writeText(name, "x", inPlace = inPlace).assertSuccess()
                writer.openAppend("log").assertSuccess().close()
                writer.tryLock("lock").assertSuccess().close()
            }
        } finally {
            testBeforeDescriptorLook.set(null)
            writer.close()
        }

        assertEquals(emptyList(), looks)
    }

    @Test
    fun `a file opened while its owner may read it is closed when its mode cannot be put back`() {
        val file = dir / "write-only"
        file.writeRaw("data")
        setFilePermissions(file, 0b010_000_000)
        var opened: FileChannel? = null
        var sets = 0
        val refusedRestore = { path: Path, bits: Int ->
            if (sets++ > 0) throw IOException("mode not put back")
            setFilePermissions(path, bits)
        }

        assertFailsWith<IOException> {
            withOwnerRead(file, refusedRestore) {
                FileChannel.open(file.toNio(), StandardOpenOption.READ).also { opened = it }
            }
        }

        assertFalse(assertNotNull(opened).isOpen)
    }
}
