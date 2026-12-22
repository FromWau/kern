package com.fromwau.kern.logger

import com.fromwau.kern.terminal.Styled
import com.fromwau.kern.terminal.out
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConsoleColorsTest {

    private fun coloured(text: Styled): String = RecordingTerminal(ansi = true).also { it.out(text) }.out

    @Test
    fun `colorize leaves the line alone when colour is disabled`() {
        val terminal = RecordingTerminal(ansi = false)
        terminal.out(colorize("plain line", LogLevel.ERROR))
        assertEquals("plain line", terminal.out)
    }

    @Test
    fun `colorize wraps each severity in its own colour`() {
        val esc = Char(27)
        assertEquals("$esc[31mboom$esc[0m", coloured(colorize("boom", LogLevel.ERROR)))
        assertEquals("$esc[33mcareful$esc[0m", coloured(colorize("careful", LogLevel.WARN)))
        // VERBOSE is the bright-black/grey slot, distinct from the plain black in the palette.
        assertEquals("$esc[90mnoise$esc[0m", coloured(colorize("noise", LogLevel.VERBOSE)))
    }

    @Test
    fun `colour follows the mode and AUTO follows the terminal`() {
        assertTrue(colors(LogFormat.TEXT, ColorMode.AUTO, terminalTakesColor = true))
        assertFalse(colors(LogFormat.TEXT, ColorMode.AUTO, terminalTakesColor = false))
        assertTrue(colors(LogFormat.TEXT, ColorMode.ALWAYS, terminalTakesColor = false))
        assertFalse(colors(LogFormat.TEXT, ColorMode.NEVER, terminalTakesColor = true))
        assertFalse(colors(LogFormat.JSON, ColorMode.ALWAYS, terminalTakesColor = true))
        assertFalse(colors({ it.message }, ColorMode.ALWAYS, terminalTakesColor = true))
    }
}
