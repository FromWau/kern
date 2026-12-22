package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class RenameNoReplaceMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a folder is not moved onto an empty folder or a file`() {
        val from = (dir / "from").also(::createDirectoriesRaw)
        val folder = (dir / "folder").also(::createDirectoriesRaw)
        val file = (dir / "file").writeRaw("kept")

        assertEquals(NoReplaceRename.TargetTaken, renameNoReplace(from, folder))
        assertEquals(NoReplaceRename.TargetTaken, renameNoReplace(from, file))

        assertEquals("kept", file.readRaw())
        assertEquals(setOf(from, folder, file), fileCalls.list(dir).toSet())
    }
}
