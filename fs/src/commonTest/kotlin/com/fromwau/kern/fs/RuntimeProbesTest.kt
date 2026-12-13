package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The probes decide which tests run; a probe broken to false would turn every test it guards into a pass.
class RuntimeProbesTest {
    // The probes work in the run folder, which exists while a test's own folder does.
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `every probe answers true off WASI and as its runtime does on WASI`() {
        val offWasi = wasiRuntime == null
        assertEquals(offWasi, chmodHere, "chmodHere")
        assertEquals(offWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(wasiRuntime != WasiRuntime.Node, exactTimesHere, "exactTimesHere")
        assertEquals(offWasi, locksHere, "locksHere")
        assertEquals(offWasi, workingDirectoryHere, "workingDirectoryHere")
    }
}
