package com.fromwau.kern.logger

import com.fromwau.kern.test.support.runShell
import com.fromwau.kern.test.support.thisTestBinary
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.SIGSEGV

/** Why no log call counts its entry on a full stack here: nothing of the program runs any more. */
class FullStackLinuxTest {
    @Test
    fun `a full stack ends the process before any catch runs`() {
        val end = runShell("ulimit -c 0; $FILLS_STACK=1 exec '${thisTestBinary()}' --ktest_filter='*StackFiller*'")

        assertEquals(-SIGSEGV, end.code, end.output)
    }
}
