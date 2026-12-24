package com.fromwau.kern.logger

import com.fromwau.kern.terminal.Styled
import com.fromwau.kern.terminal.escapeControls
import com.fromwau.kern.terminal.out
import com.fromwau.kern.terminal.plain
import com.fromwau.kern.terminal.test.RecordingTerminal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class ConsoleColorsTest {

    private fun coloured(text: Styled): String = RecordingTerminal(ansi = true).also { it.out(text) }.out

    @Test
    fun `a level style leaves the line alone when colour is disabled`() {
        val terminal = RecordingTerminal(ansi = false)
        terminal.out(LogLevel.ERROR.style("plain line"))
        assertEquals("plain line", terminal.out)
    }

    @Test
    fun `each level has its own colour`() {
        val esc = Char(27)
        assertEquals("$esc[31mboom$esc[0m", coloured(LogLevel.ERROR.style("boom")))
        assertEquals("$esc[33mcareful$esc[0m", coloured(LogLevel.WARN.style("careful")))
        // VERBOSE is the bright-black/grey slot, distinct from the plain black in the palette.
        assertEquals("$esc[90mnoise$esc[0m", coloured(LogLevel.VERBOSE.style("noise")))
    }

    @Test
    fun `colour follows the mode and AUTO follows the terminal`() {
        assertTrue(ColorMode.AUTO.colors(terminalTakesColor = true))
        assertFalse(ColorMode.AUTO.colors(terminalTakesColor = false))
        assertTrue(ColorMode.ALWAYS.colors(terminalTakesColor = false))
        assertFalse(ColorMode.NEVER.colors(terminalTakesColor = true))
    }

    /** What a console sink writes for a warning in [format], on a terminal that takes colour or not. */
    private fun written(format: LogFormat, ansi: Boolean): String {
        val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.WARN, "disk is slow")
        val terminal = RecordingTerminal(ansi = ansi)
        terminal.out(consoleLine(styledRenderer(format)(entry, Timestamp.Off)))
        return terminal.out
    }

    @Test
    fun `a format of your own colours what it styles and nothing else`() {
        val esc = Char(27)
        val whole = LogFormat { it.level.style("${it.level} ${it.message.escapeControls()}") }
        val part = LogFormat { it.level.style("${it.level}") + " ${it.message.escapeControls()}" }
        val none = LogFormat { "${it.level} ${it.message.escapeControls()}" }

        assertEquals("$esc[33mWARN disk is slow$esc[0m\n", written(whole, ansi = true))
        assertEquals("$esc[33mWARN$esc[0m disk is slow\n", written(part, ansi = true))
        assertEquals("WARN disk is slow\n", written(none, ansi = true))
        listOf(whole, part, none).forEach { assertEquals("WARN disk is slow\n", written(it, ansi = false)) }
    }

    @Test
    fun `the text format is coloured for its level also inside a format of your own and JSON is not`() {
        val esc = Char(27)
        val text = "WARN    app - disk is slow"

        assertEquals("$esc[33m$text$esc[0m\n", written(LogFormat.TEXT, ansi = true))
        assertTrue(written({ plain("> ", LogFormat.TEXT.render(it)) }, ansi = true).startsWith("> $esc[33m"))
        assertFalse(esc in written(LogFormat.JSON, ansi = true))
    }

    @Test
    fun `a sink that is no terminal gets the text of a styled line`() {
        val entry = LogEntry(Instant.fromEpochSeconds(0), "app", LogLevel.WARN, "disk is slow")

        assertEquals("WARN disk", lineRenderer { it.level.style("${it.level}") + " disk" }(entry, Timestamp.Off))
    }

    @Test
    fun `an entry whose format threw is coloured as the text line it becomes`() {
        val lines = mutableListOf<String>()

        withRenderingReportsTo({}) { lines += written({ error("broken") }, ansi = true) }

        assertEquals(listOf("${Char(27)}[33mWARN    app - disk is slow${Char(27)}[0m\n"), lines)
    }
}
