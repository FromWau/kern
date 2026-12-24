package com.fromwau.kern.logger

import com.fromwau.kern.terminal.Style
import com.fromwau.kern.terminal.Styled
import com.fromwau.kern.terminal.blue
import com.fromwau.kern.terminal.bold
import com.fromwau.kern.terminal.brightBlack
import com.fromwau.kern.terminal.plain
import com.fromwau.kern.terminal.red
import com.fromwau.kern.terminal.white
import com.fromwau.kern.terminal.yellow

/** Whether styled text on a console is coloured, given what the stream's terminal would accept under `AUTO`. */
internal fun ColorMode.colors(terminalTakesColor: Boolean): Boolean = when (this) {
    ColorMode.AUTO -> terminalTakesColor
    ColorMode.ALWAYS -> true
    ColorMode.NEVER -> false
}

/**
 * The colour of this level in a [LogFormat.TEXT] line on a console, for a [LogFormat] of your own:
 *
 * ```kotlin
 * val short = LogFormat { entry -> entry.level.style("${entry.level}") + " ${entry.message.escapeControls()}" }
 * ```
 */
public val LogLevel.style: Style
    get() = when (this) {
        LogLevel.VERBOSE -> brightBlack
        LogLevel.DEBUG -> blue
        LogLevel.INFO, LogLevel.OFF -> white
        LogLevel.WARN -> yellow
        LogLevel.ERROR -> red
        LogLevel.WTF -> bold + red
    }

/** [line] as a console sink writes it, with its line break. */
internal fun consoleLine(line: CharSequence): Styled = plain(line, "\n")
