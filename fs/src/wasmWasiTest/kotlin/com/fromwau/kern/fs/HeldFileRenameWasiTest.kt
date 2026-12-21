package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString

/** wasmtime on Windows opens a file without FILE_SHARE_DELETE, so a rename of a file kern holds open answers EACCES. */
class HeldFileRenameWasiTest {
    private val dir = newTempDir()
    private val from = dir / "a.tmp"
    private val target = dir / "a.txt"

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** A file at [from] holding [content], renamed by [rename]. */
    private fun heldFile(
        content: String,
        rename: (from: Path, to: Path) -> Unit,
    ): DescriptorFile {
        val oflags = OpenFlag.CREAT.bit or OpenFlag.EXCL.bit
        val fd = openAt(from, oflags, Right.READ_AND_WRITE_FILE, fdflags = 0, follow = false)
        val file = DescriptorFile(from, fd, rename)
        file.sink()
            .buffered()
            .use { it.writeString(content) }
        return file
    }

    /** [renameOver] with its first call refused with EACCES, as wasmtime on Windows refuses it while a file is held. */
    private fun refusedOnce(): (Path, Path) -> Unit {
        var calls = 0
        return { from, to ->
            if (calls++ == 0) throw wasiFailure(from, Errno.EACCES.wasi)
            renameOver(from, to)
        }
    }

    @Test
    fun `a rename refused with EACCES while the file is held moves it closed and holds it again at its new name`() {
        val file = heldFile("new", refusedOnce())
        file.keepForReading()
        val key = from.fileKey()

        file.moveTo(target)

        file.use {
            assertEquals("new", it.source().buffered().readString())
            assertEquals(key, target.fileKey())
            assertEquals(3L, it.info().size)
        }
        assertEquals(null, followedFoundOrNull(from))
    }

    @Test
    fun `a backup moved closed is held again for writing as before`() {
        val file = heldFile("old", refusedOnce())

        file.moveTo(target)

        file.use { held ->
            held.sink()
                .buffered()
                .use { it.writeString("er") }
        }
        assertEquals("older", target.readRaw())
    }

    @Test
    fun `a file swapped in at the new name before it is held again fails the move`() {
        var calls = 0
        val file = heldFile("new") { from, to ->
            calls++
            if (calls == 1) throw wasiFailure(from, Errno.EACCES.wasi)
            renameOver(from, to)
            val other = (dir / "other").writeRaw("other")
            renameOver(other, to)
        }
        file.keepForReading()

        assertFailsWith<HeldFileSwapped> { file.moveTo(target) }

        file.close()
        assertEquals("other", target.readRaw())
    }

    @Test
    fun `a rename refused for another reason fails with it and keeps the file held where it was`() {
        val file = heldFile("new") { from, _ -> throw wasiFailure(from, Errno.EXDEV.wasi) }

        val failure = assertFailsWith<OsCallFailure> { file.moveTo(target) }

        assertEquals(Errno.EXDEV.wasi, failure.errno)
        file.use { assertEquals("new", it.source().buffered().readString()) }
        assertEquals(null, followedFoundOrNull(target))
    }

    @Test
    fun `a second rename that fails keeps the file held where it was`() {
        var calls = 0
        val file = heldFile("new") { from, _ ->
            val errno = if (calls++ == 0) Errno.EACCES else Errno.EBUSY
            throw wasiFailure(from, errno.wasi)
        }

        val failure = assertFailsWith<OsCallFailure> { file.moveTo(target) }

        assertEquals(Errno.EBUSY.wasi, failure.errno)
        file.use {
            assertEquals("new", it.source().buffered().readString())
            assertEquals(3L, it.info().size)
        }
        assertEquals(null, followedFoundOrNull(target))
    }

    @Test
    fun `a file that could not be held again answers no other file's info`() {
        var calls = 0
        val file = heldFile("new") { from, to ->
            calls++
            if (calls == 1) throw wasiFailure(from, Errno.EACCES.wasi)
            renameOver(from, to)
            renameOver((dir / "other").writeRaw("other"), to)
        }
        assertFailsWith<HeldFileSwapped> { file.moveTo(target) }
        val intruder = openAt(dir / "intruder", OpenFlag.CREAT.bit, Right.READ_AND_WRITE_FILE, fdflags = 0, follow = false)

        try {
            assertFailsWith<OsCallFailure> { file.info() }
        } finally {
            closeFd(intruder, dir / "intruder")
            file.close()
        }
    }
}
