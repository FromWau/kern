package com.fromwau.kern.exec

import platform.posix.SIGHUP
import kotlin.test.Test
import kotlin.test.assertTrue

class ChildSignalsLinuxTest {
    @Test
    fun `an ignore set with the three-argument flag stays ignored in a child`() {
        val ignored = withSignalIgnoredAsThreeArguments(SIGHUP) { childSignals("SigIgn") }

        assertTrue(ignored.has(SIGHUP), "SigIgn ${ignored.toString(16)}")
    }
}
