package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.map
import kotlinx.io.buffered
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class FileOpensMingwTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    @Test
    fun `an open for reading or writing follows a link whatever followLinks says`() {
        val file = (dir / "a.txt").writeRaw("old")
        val link = links.make(dir / "link", Path("a.txt"))

        val read = openFileSource(link, followLinks = false)
            .buffered()
            .use { it.readString() }
        openFileSink(link, append = false, followLinks = false)
            .buffered()
            .use { it.writeString("new") }

        assertEquals("old", read)
        assertEquals("new", file.readRaw())
        assertEquals(Ok(true), link.isSymlink())
    }

    @Test
    fun `NUL is a character device that only a read with streams reads and it holds nothing`() {
        val nul = Path("NUL")

        assertEquals(Ok(FileType.CharacterDevice), nul.fileType())
        assertEquals(Ok(0), nul.readBytes(streams = true).map { it.size })
        assertEquals(Err(FileError.NotRegularFile(nul, FileType.CharacterDevice)), nul.readBytes())
    }
}
