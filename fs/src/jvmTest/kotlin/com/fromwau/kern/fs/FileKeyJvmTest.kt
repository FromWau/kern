package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class FileKeyJvmTest {
    private val dir = newTempDir()
    private val folder = (dir / "folder").also { createDirectoriesRaw(it) }
    private val other = (dir / "other").also { createDirectoriesRaw(it) }

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a folder held open has the key its path gives and another folder has another`() {
        val held = heldKeyOf(folder)

        assertEquals(folder.fileKey(), held)
        assertNotEquals(other.fileKey(), held)
    }

    /** The key of a descriptor held open on [path]. */
    private fun heldKeyOf(path: Path): FileKey? = FfmFiles.calls().posix.pinFolder(path).use { it.key }
}
