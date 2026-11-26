package com.fromwau.kern.exec

import platform.posix.SIGPIPE
import kotlin.test.Test
import kotlin.test.assertTrue

class StdinSignalTest {
    // Set here, so the test does not depend on how its runner started this process; a SIGPIPE would end the run.
    @Test
    fun `stdin for a child that never reads it leaves this process alive with SIGPIPE at its default`() {
        val events = withSignalDefault(SIGPIPE) {
            sh("exit 0").copy(stdin = Stdin.Bytes(ByteArray(1024 * 1024))).events()
        }

        assertTrue(ChildEvent.Exited(0) in events, "$events")
    }
}
