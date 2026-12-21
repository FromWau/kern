package com.fromwau.kern.fs.test

import kotlin.test.Test
import kotlin.test.assertEquals

// The probes and host decisions choose which tests run; one wrongly false would turn every test it guards into a pass.
class RuntimeProbesTest {
    @Test
    fun `every probe answers true off WASI and as its runtime does on WASI`() {
        val offWasi = wasiRuntime == null
        assertEquals(offWasi, chmodHere, "chmodHere")
        assertEquals(offWasi, anyLinkTargetHere, "anyLinkTargetHere")
    }

    @Test
    fun `a file time finer than the second is kept wherever the exact time tests run`() {
        assertEquals(exactTimesHere, keepsExactTimes())
    }
}
