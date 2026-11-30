package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.SystemFileSystem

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
            SystemFileSystem.atomicMove(rootPath, moved)
            createDirectoriesRaw(rootPath)
        }

        assertEquals(Err(FileError.FolderReplaced(root)), written)
        assertEquals(emptyMap(), moved.tree())
    }
}
