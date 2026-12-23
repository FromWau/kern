package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ReparsePointsMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a junction to a folder reads as a link holding that folder`() {
        val target = dir / "target"
        createDirectoriesRaw(target)
        val junction = makeJunction(dir / "junction", target)

        assertEquals(Ok(FileType.Symlink), junction.fileType(followLinks = false))
        assertEquals(Ok(FileType.Directory), junction.fileType())
        assertEquals(Ok(true), junction.isSymlink())
        assertEquals(Ok(Path(userSpelling(target.windowsName(), ::fullPathOrNull))), junction.readSymlink())
    }

    @Test
    fun `deleting a junction removes the link and keeps its target folder`() {
        val target = dir / "target"
        createDirectoriesRaw(target)
        (target / "kept.txt").writeRaw("kept")
        val junction = makeJunction(dir / "junction", target)

        assertEquals(Ok(Unit), junction.delete())

        assertEquals(Err(FileError.NotFound(junction)), junction.fileType(followLinks = false))
        assertEquals(Ok(FileType.Regular), (target / "kept.txt").fileType())
    }

    @Test
    fun `a WSL symlink is a link whose target cannot be read`() {
        val link = (dir / "link").writeRaw("")
        setReparsePoint(link, wslSymlinkData())

        assertEquals(Ok(FileType.Symlink), link.fileType(followLinks = false))
        val _ = link.readSymlink().assertError<FileError.Inaccessible>()
    }

    // A deduplicated file keeps its data behind a reparse point that names nothing else, as a cloud placeholder does.
    // Without the filter that reads such data, following one fails, so only what is there itself is looked at.
    @Test
    fun `a reparse point that names no other entry reads as the file or folder it is`() {
        val file = (dir / "big.iso").writeRaw("data")
        val folder = dir / "folder"
        createDirectoriesRaw(folder)
        setReparsePoint(file, dedupData())
        setReparsePoint(folder, dedupData())

        assertEquals(Ok(FileType.Regular), file.fileType(followLinks = false))
        assertFalse(isSymlink(file))
        assertEquals(Ok(FileType.Directory), folder.fileType(followLinks = false))
        assertFalse(isSymlink(folder))
    }

    /** The REPARSE_DATA_BUFFER of a deduplicated file, its tag and four bytes of data. */
    private fun dedupData(): ByteArray {
        val tag = DEDUP_TAG.toInt()
        val header = listOf(tag, tag shr 8, tag shr 16, tag shr 24, 4, 0, 0, 0)
        return (header + listOf(1, 2, 3, 4)).map { it.toByte() }.toByteArray()
    }

    private companion object {
        const val DEDUP_TAG = 0x8000_0013u
    }
}
