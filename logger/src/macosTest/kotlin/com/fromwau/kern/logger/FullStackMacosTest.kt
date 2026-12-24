package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.posix.SIGBUS
import platform.posix.SIGSEGV
import platform.posix.system

/** Why no log call counts its entry on a full stack here: nothing of the program runs any more. */
@OptIn(ExperimentalForeignApi::class)
class FullStackMacosTest {
    @Test
    fun `a full stack ends the process before any catch runs`() {
        val self = NSBundle.mainBundle.executablePath ?: error("no path of this program")

        val status = system("$FILLS_STACK=1 exec '$self' --ktest_filter='*StackFiller*' > /dev/null 2>&1")

        // The signal that ended it, as `wait` tells it.
        assertTrue((status and 0x7f) in listOf(SIGSEGV, SIGBUS), "status $status")
    }
}
