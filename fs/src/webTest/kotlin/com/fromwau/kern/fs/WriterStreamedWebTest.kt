package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.io.IOException
import kotlinx.io.files.SystemFileSystem

/** What a streamed write leaves where Node.js reaches a writer's folders by path and its root is replaced in fill. */
class WriterStreamedWebTest {
    private val dir = newTempDir()
    private val rootPath = (dir / "root").also { createDirectoriesRaw(it) }
    private val moved = dir / "moved"

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private fun replaceRoot() {
        SystemFileSystem.atomicMove(rootPath.io, moved.io)
        createDirectoriesRaw(rootPath)
    }

    @Test
    fun `a write by rename leaves its temp in the folder the root went to as a leftover`() {
        if (testHostOs == HostOs.Windows) return
        val writer = rootPath.writer().assertSuccess()

        val written = writer.writeStreamed("notes.txt") { out ->
            out.writeText("new").assertSuccess()
            replaceRoot()
        }
        writer.close()

        assertIs<FileError.FolderReplaced>(assertIs<Err<FileError>>(written).error)
        val temp = assertIs<Leftover.Temp>(moved.leftoversIn().assertSuccess().found.single())
        assertEquals("new", temp.copy.readText().assertSuccess())
    }

    @Test
    fun `an in-place write of a new file leaves it as written in the folder the root went to`() {
        if (testHostOs == HostOs.Windows) return
        val writer = rootPath.writer().assertSuccess()

        val written = writer.writeStreamed("notes.txt", inPlace = true) { out ->
            out.writeText("new").assertSuccess()
            replaceRoot()
        }
        writer.close()

        assertIs<FileError.FolderReplaced>(assertIs<Err<FileError>>(written).error)
        assertEquals(mapOf("notes.txt" to "new"), moved.tree())
    }

    @Test
    fun `an in-place write of a file leaves it as written beside its backup in the folder the root went to`() {
        if (testHostOs == HostOs.Windows) return
        val writer = rootPath.writer().assertSuccess()
        (rootPath / "notes.txt").writeRaw("old")

        val written = writer.writeStreamed("notes.txt", inPlace = true) { out ->
            out.writeText("new").assertSuccess()
            replaceRoot()
        }
        writer.close()

        assertIs<FileError.FolderReplaced>(assertIs<Err<FileError>>(written).error)
        assertEquals("new", (moved / "notes.txt").readText().assertSuccess())
        val backup = assertIs<Leftover.Backup>(moved.leftoversIn().assertSuccess().found.single())
        assertEquals("old", backup.copy.readText().assertSuccess())
    }

    @Test
    fun `on Windows a root cannot be moved while a file in it is written`() {
        if (testHostOs != HostOs.Windows) return
        val writer = rootPath.writer().assertSuccess()

        for (inPlace in listOf(false, true)) {
            val written = writer.writeStreamed("notes.txt", inPlace = inPlace) { out ->
                out.writeText("new $inPlace").assertSuccess()
                assertFailsWith<IOException> { SystemFileSystem.atomicMove(rootPath.io, moved.io) }
            }

            written.assertSuccess()
            assertEquals(mapOf("notes.txt" to "new $inPlace"), rootPath.tree())
        }
        writer.close()
    }

    @Test
    fun `a throw out of an inPlace fill whose folder cannot be looked up still tries to put the file back`() {
        if (testHostOs == HostOs.Windows) return
        val writer = rootPath.writer().assertSuccess()
        createDirectoriesRaw(rootPath / "sub")
        (rootPath / "sub" / "notes.txt").writeRaw("old")

        val thrown = try {
            assertFailsWith<IllegalStateException> {
                writer.writeStreamed("sub/notes.txt", inPlace = true) { out ->
                    out.writeText("new").assertSuccess()
                    rootPath.chmod(0).assertSuccess()
                    error("caller failed")
                }
            }
        } finally {
            rootPath.chmod(0b111_101_101).assertSuccess()
        }
        writer.close()

        // Root looks up a folder whatever its mode, so there the file was put back.
        if ((rootPath / "sub" / "notes.txt").readRaw() == "old") return
        // A failed lookup proves nothing, so the file is put back, and why it could not be is told.
        assertTrue(thrown.suppressedExceptions.isNotEmpty())
    }
}
