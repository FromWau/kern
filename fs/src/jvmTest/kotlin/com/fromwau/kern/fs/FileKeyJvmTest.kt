package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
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

    /** The key FFM reads from a descriptor held open on [path], as a writer's pin reads it. */
    private fun heldKeyOf(path: Path): FileKey {
        val calls = FfmFiles.calls()
        val fd = (calls.openAt(AT_FDCWD, path.encodedBytes(), PIN_OPEN) as Opened.Fd).fd
        try {
            return calls.keyOf(fd, path)
        } finally {
            calls.close(fd)
        }
    }
}
