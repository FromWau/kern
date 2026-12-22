package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test

/** A walk on a file system that ignores case, as macOS and Windows have by default. */
class WalkIgnoredCaseTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a link that spells a folder in another case leads to that folder`() {
        (dir / "Probe").writeRaw("probe")
        if (!(dir / "probe").exists()) return println("skipped: names differing in case are different files here")

        assertCaseTellsNoFoldersApart(dir)
    }
}
