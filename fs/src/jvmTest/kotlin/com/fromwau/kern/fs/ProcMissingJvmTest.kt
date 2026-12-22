package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProcMissingJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `without proc a folder is reached by its path`() {
        createDirectoriesRaw(dir / "sub")

        val level = assertIs<PathLevel>(openLevel(dir.realPath().assertSuccess(), procHere = false))

        level.child(OsString("sub")).use { assertEquals(emptyList(), it.list()) }
    }
}
