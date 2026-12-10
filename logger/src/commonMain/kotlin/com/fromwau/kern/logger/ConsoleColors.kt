package com.fromwau.kern.logger

import com.fromwau.kern.terminal.Style
import com.fromwau.kern.terminal.Styled
import com.fromwau.kern.terminal.blue
import com.fromwau.kern.terminal.bold
import com.fromwau.kern.terminal.brightBlack
import com.fromwau.kern.terminal.red
import com.fromwau.kern.terminal.white
import com.fromwau.kern.terminal.yellow

/** Whether a console line is coloured, given what the stream's terminal would accept under `AUTO`. */
internal fun colors(format: LogFormat, mode: ColorMode, terminalTakesColor: Boolean): Boolean =
    format == LogFormat.TEXT && when (mode) {
        ColorMode.AUTO -> terminalTakesColor
        ColorMode.ALWAYS -> true
        ColorMode.NEVER -> false
    }

/** The colour each severity prints in. */
private val LogLevel.style: Style
    get() = when (this) {
        LogLevel.VERBOSE -> brightBlack
        LogLevel.DEBUG -> blue
        LogLevel.INFO, LogLevel.OFF -> white
        LogLevel.WARN -> yellow
        LogLevel.ERROR -> red
        LogLevel.WTF -> bold + red
    }

/** [line] in the colour of its severity. */
internal fun colorize(line: String, level: LogLevel): Styled = level.style(line)
