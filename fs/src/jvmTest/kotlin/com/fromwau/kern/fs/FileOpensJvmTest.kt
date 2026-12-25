package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.mkfifo
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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

        val written = assertFailsWith<NotRegularFileFailure> { openFileSink(fifo, append = false).close() }
        assertEquals(FileType.Fifo, written.type)
        assertEquals(FileType.Fifo, fifo.openAppend().assertError<FileError.NotRegularFile>().type)
    }
}
