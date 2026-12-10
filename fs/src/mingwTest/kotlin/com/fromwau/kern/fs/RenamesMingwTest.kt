package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.io.files.Path

class RenamesMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a folder moved onto a folder that holds entries is refused as not empty`() {
        val from = Path(dir, "from").also(::createDirectoriesRaw)
        val onto = Path(dir, "onto").also(::createDirectoriesRaw)
        Path(onto, "a.txt").writeRaw("a")

        val failure = moveReplacing(from, onto)

        assertEquals("$from: windows error 145", failure?.message)
        assertTrue(Path(onto, "a.txt").exists())
    }
}
