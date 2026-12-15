package com.fromwau.kern.fs

import com.fromwau.kern.result.Err
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class OnlyUtf8NamesTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name not in UTF-8 answers InvalidName NotUtf8 where only UTF-8 names are held`() {
        if (!onlyUtf8NamesHere) return println(HOLDS_ANY_NAME)
        for (name in oddNames()) {
            val path = dir / name
            val notUtf8 = Err(FileError.InvalidName(path, NameProblem.NotUtf8))
            assertEquals(notUtf8, path.writeText("x"))
            assertEquals(notUtf8, path.createDirectories())
        }
    }

    private companion object {
        const val HOLDS_ANY_NAME = "skipped: this file system holds names not in UTF-8"
    }
}
