package com.fromwau.kern.logger

/**
 * How a sink renders an entry: [TEXT] is a line for a human to read, with local wall-clock time, level, tag and
 * message. [JSON] is one object per line, timestamped in UTC, for a log shipper to parse. For any other line, pass a
 * lambda:
 *
 * ```kotlin
 * import com.fromwau.kern.terminal.escapeControls   // needs the dependency com.fromwau.kern:terminal
 *
 * val short = LogFormat { entry -> "${entry.level} ${entry.message.escapeControls()}" }
 * ```
 *
 * The line breaks in a format of your own are yours: the sink adds one after the line and changes nothing in it. Keep
 * [com.fromwau.kern.terminal.escapeControls] around text you do not control, or a line break in it starts a line that
 * reads like another entry. The line holds only what you put in it, so write [LogEntry.fields], [LogEntry.throwable]
 * and [LogEntry.error] too, or they are lost. [SinkConfig.timestamp] and [ColorMode] have no effect on such a format.
 *
 * A sink runs it on its own worker, so a format that several sinks share may run on several threads at once. When it
 * throws, the sink writes that entry as [TEXT], and reports the throw with its stack trace to standard error and to
 * the other sinks, once per kind of throw for each sink.
 */
public fun interface LogFormat {
    /**
     * [entry] as the sink writes it, without the line break after it. Called by you, a format of your own that throws
     * throws here too; only a sink falls back to [TEXT].
     */
    public fun render(entry: LogEntry): String

    public companion object {
        /**
         * `<time> <LEVEL> <tag> - <message> key=value ... error=...`, with a stack trace on the lines below.
         *
         * Only an entry's first line starts at the margin: the further lines of its message and its stack trace are
         * indented by four spaces. Text you log cannot look like another entry or steer the terminal either: every
         * control character, and in a tag, a field or an error every line break and tab too, is written as
         * [com.fromwau.kern.terminal.escapeControls] writes it, so a backslash comes out as two.
         */
        public val TEXT: LogFormat
            get() {
                // Not a value, which would load on the stack of whoever first names a format.
                if (!hasMadeLogger) makeRoomForLogger()
                return TextFormat
            }

        /**
         * One JSON object per line: `timestamp`, `tag`, `level`, `message`, `fields`, `stackTrace`, `error`.
         *
         * It is one object also for an entry that cannot be read, such as one whose map of fields throws: the first
         * 1,000 characters of the message, and in `error` what threw. Every control character is escaped as JSON does,
         * and so are U+007F to U+009F, U+2028 and U+2029, so no line steers a terminal.
         */
        public val JSON: LogFormat
            get() {
                if (!hasMadeLogger) makeRoomForLogger()
                return JsonFormat
            }
    }
}

/** Whether a [LogFormat.TEXT] line on a console is wrapped in ANSI colour. A line of any other format never is. */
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
