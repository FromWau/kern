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
    fun `every probe answers true everywhere but WASI`() {
        val everywhereButWasi = programsRunHere
        assertEquals(everywhereButWasi, chmodHere, "chmodHere")
        assertEquals(everywhereButWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(everywhereButWasi, exactTimesHere, "exactTimesHere")
        assertEquals(everywhereButWasi, locksHere, "locksHere")
    }
}
