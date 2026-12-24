package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKStringFromUtf16
import platform.posix._putenv
import platform.posix.system
import platform.windows.GetModuleFileNameW

private const val LONGEST_PATH = 32_768

/** Why no log call counts its entry on a full stack here: nothing of the program runs any more. */
@OptIn(ExperimentalForeignApi::class)
class FullStackMingwTest {
    @Test
    fun `a full stack ends the process before any catch runs`() {
        val self = memScoped {
            val path = allocArray<UShortVar>(LONGEST_PATH)
            GetModuleFileNameW(null, path, LONGEST_PATH.toUInt())
            path.toKStringFromUtf16()
        }
        // Without the variable the same program ends well, so the status below is that of its full stack.
        assertEquals(0, run(self))
        val _ = _putenv("$FILLS_STACK=1")

        val status = try {
            run(self)
        } finally {
            val _ = _putenv("$FILLS_STACK=")
        }

        assertNotEquals(0, status)
        assertNotEquals(CAUGHT, status)
    }

    // cmd takes the outer quotes away where there are more than two.
    private fun run(self: String): Int = system("\"\"$self\" --ktest_filter=*StackFiller* > NUL 2>&1\"")
}
