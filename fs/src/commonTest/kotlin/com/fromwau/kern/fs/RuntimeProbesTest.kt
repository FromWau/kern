package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The probes and host decisions choose which tests run; one wrongly false would turn every test it guards into a pass.
class RuntimeProbesTest {
    // The probes work in the run folder, which exists while a test's own folder does.
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `every probe answers true off WASI and as its runtime does on WASI`() {
        val offWasi = !underWasi
        assertEquals(offWasi, chmodHere, "chmodHere")
        assertEquals(offWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(offWasi, workingDirectoryHere, "workingDirectoryHere")
    }

    @Test
    fun `a lock is taken wherever the lock tests run`() {
        assertEquals(locksHere, lockUnsupportedHere(dir) == null)
    }
}
