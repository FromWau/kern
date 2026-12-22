package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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

    @Test
    fun `a file replaced between its open and its mode is opened again`() {
        val file = dir / "file"
        file.writeRaw("first")
        val opened = mutableListOf<FileChannel>()

        val reached = openReached(file, followLinks = false, permissions = 0b110_000_000) {
            FileChannel.open(file.toNio(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS).also {
                opened += it
                if (opened.size == 1) {
                    fileCalls.move(file, dir / "first")
                    file.writeRaw("second one")
                }
            }
        }

        assertEquals(listOf(false, true), opened.map { it.isOpen })
        assertEquals("second one".length.toLong(), reached.channel.size())
        assertEquals("second one".length.toLong(), reached.reach.info().size)
        reached.reach.close()
        reached.channel.close()
    }

    @Test
    fun `a file whose name keeps leading elsewhere is refused with no mode set`() {
        val victim = dir / "victim"
        victim.writeRaw("kept")
        val before = ownFileInfoAt(victim)
        // A hard link is the file outside itself, which no open can tell by its type.
        val replacements = listOf<(Path) -> Unit>(
            { it.createSymlink(victim).assertSuccess() },
            { Files.createLink(it.toNio(), victim.toNio()) },
        )
        for (replace in replacements) {
            val opened = mutableListOf<FileChannel>()
            val file = dir / "file"

            val failure = assertFailsWith<IOException> {
                openReached(file, followLinks = false, permissions = 0b111_000_000) {
                    fileCalls.delete(file, mustExist = false)
                    val created = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                    FileChannel.open(file.toNio(), created).also {
                        opened += it
                        fileCalls.delete(file, mustExist = true)
                        replace(file)
                    }
                }
            }

            assertTrue(file.toString() in failure.toString(), "$failure")
            assertTrue(opened.none { it.isOpen })
            assertEquals(before.permissions, ownFileInfoAt(victim).permissions)
        }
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
