package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals

/** What the logger itself writes to standard error. */
class FailureLinesTest {
    private val esc = Char(27)

    @Test
    fun `the lines after the first are indented and every control code is escaped`() {
        val message = "kern.logger: sink \"a\nb$esc[2J\" threw\nBroken: x\r\n\tat C:\\a\n"

        assertEquals(
            "kern.logger: sink \"a\n    b\\033[2J\" threw\n    Broken: x\n    \tat C:\\\\a",
            failureLines(message),
        )
    }

    @Test
    fun `a message that cannot be escaped keeps what it says up to the first character that may need it`() {
        assertEquals(
            "kern.logger: sink \"a",
            failureLines("kern.logger: sink \"a\nkern.logger: forged") { throw OutOfMemory() },
        )
        assertEquals("kern.logger: ", failureLines("kern.logger: ${esc}[2J") { throw OutOfMemory() })
    }

    private class OutOfMemory : Error()
}
