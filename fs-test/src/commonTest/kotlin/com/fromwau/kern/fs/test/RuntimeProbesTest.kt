package com.fromwau.kern.fs.test

import kotlin.test.Test
import kotlin.test.assertEquals

// The probes decide which tests run; a probe broken to false would turn every test it guards into a pass.
class RuntimeProbesTest {
    @Test
    fun `every probe answers true everywhere but WASI`() {
        val everywhereButWasi = !underWasi
        assertEquals(everywhereButWasi, chmodHere, "chmodHere")
        assertEquals(everywhereButWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(everywhereButWasi, exactTimesHere, "exactTimesHere")
    }
}
