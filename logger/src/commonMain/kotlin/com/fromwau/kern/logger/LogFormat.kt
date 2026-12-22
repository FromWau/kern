package com.fromwau.kern.logger

/**
 * How a sink renders an entry: [TEXT] is a line for a human to read, with local wall-clock time, level, tag and
 * message. [JSON] is one object per line, timestamped in UTC, for a log shipper to parse.
 */
public enum class LogFormat {
    /**
     * `<time> <LEVEL> <tag> - <message> key=value ... error=...`, with a stack trace on the lines below.
     *
     * Only an entry's first line starts at the margin: the further lines of its message and its stack trace are
     * indented by four spaces. Text you log cannot look like another entry or steer the terminal either: every control
     * character, and in a tag, a field or an error every line break and tab too, is written as
     * [com.fromwau.kern.terminal.escapeControls] writes it, so a backslash comes out as two.
     */
    TEXT,

    /** One JSON object per line: `timestamp`, `tag`, `level`, `message`, `fields`, `stackTrace`, `error`. */
    JSON,
}

/** Whether a console line is wrapped in ANSI colour. A [LogFormat.JSON] line never is. */
public enum class ColorMode {
    /**
     * Colour when the stream is a terminal, unless the environment's colour variables say otherwise, as
     * [com.fromwau.kern.terminal.ansiEnabled] decides.
     */
    AUTO,

    /** Colour even when the stream is a pipe or a file, as CI logs usually want. */
    ALWAYS,

    /** Never colour. */
    NEVER,
}
