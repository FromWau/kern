package com.fromwau.kern.fs.test

import kotlin.test.Test
import kotlin.test.assertEquals

// The probes decide which tests run; a probe broken to false would turn every test it guards into a pass.
class RuntimeProbesTest {
    @Test
    fun `every probe answers true off WASI and as its runtime does on WASI`() {
        val offWasi = wasiRuntime == null
        assertEquals(offWasi, chmodHere, "chmodHere")
        assertEquals(offWasi, anyLinkTargetHere, "anyLinkTargetHere")
        assertEquals(wasiRuntime != WasiRuntime.Node, exactTimesHere, "exactTimesHere")
    }
}
