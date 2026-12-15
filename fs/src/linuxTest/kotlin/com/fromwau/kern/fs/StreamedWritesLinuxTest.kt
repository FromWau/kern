package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.io.files.SystemFileSystem
import platform.posix.geteuid

class StreamedWritesLinuxTest {
    private val dir = newTempDir()
    private val rootPath = (dir / "root").also { createDirectoriesRaw(it) }

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a root replaced while fill runs leaves no temp in the folder it went to`() {
        val writer = rootPath.writer().assertSuccess()
        val root = rootPath.realPath().assertSuccess()
        val moved = dir / "moved"

        val written = writer.writeStreamed("notes.txt") { out ->
            out.writeText("new").assertSuccess()
            SystemFileSystem.atomicMove(rootPath.io, moved.io)
            createDirectoriesRaw(rootPath)
        }
        writer.close()

        assertEquals(Err(FileError.FolderReplaced(root)), written)
        assertEquals(emptyMap(), moved.tree())
    }

    @Test
    fun `a file that cannot be put back in the folder the root went to is RestoreFailed`() {
        // Root writes a file whatever its mode, so it would be put back.
        if (geteuid() == 0u) return
        val writer = rootPath.writer().assertSuccess()
        (rootPath / "notes.txt").writeRaw("old")
        val moved = dir / "moved"

        val written = writer.writeStreamed("notes.txt", inPlace = true) { out ->
            out.writeText("new").assertSuccess()
            SystemFileSystem.atomicMove(rootPath.io, moved.io)
            createDirectoriesRaw(rootPath)
            (moved / "notes.txt").chmod(0b100_100_100).assertSuccess()
        }
        writer.close()

        assertIs<FileError.RestoreFailed>(assertIs<Err<FileError>>(written).error)
    }
}
