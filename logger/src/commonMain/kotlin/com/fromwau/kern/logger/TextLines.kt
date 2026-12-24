package com.fromwau.kern.logger

import com.fromwau.kern.terminal.escapeControls

// Not in Rendering.kt, whose formats would then load in the log call that reports a throw.

/** Starts every line of a text entry after its first, so a line that starts at the margin starts an entry. */
private const val INDENT = "    "

/** Text of several lines with every control code but its line breaks and tabs escaped. */
internal fun String.escapedLines(): String =
    // Windows ends a line with both, the JVM there each line of a stack trace too.
    replace("\r\n", "\n").escaped(keepLayout = true)

internal fun String.indented(): String = replace("\n", "\n$INDENT")

internal fun String.escaped(keepLayout: Boolean = false): String = escapeControls(keepLayout)
