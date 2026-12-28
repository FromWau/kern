package com.fromwau.kern.logger

/**
 * For each level, the counter of each sink that takes it, by the sink's place in its config; null for one that does not
 * take it. A counter is an array of one number: how many log calls had no room to queue their entry for that sink.
 *
 * Arrays alone, since a log call counts where the stack has no room for a call, and on JS reading a property of another
 * object is one. Two threads that count at the same moment may count as one, which is accepted.
 */
internal typealias NoRoomCounts = Array<Array<IntArray?>>

internal fun noRoomCounts(severities: IntArray, counters: List<IntArray>): NoRoomCounts =
    Array(LogLevel.entries.size) { severity ->
        Array(counters.size) { index ->
            counters[index].takeIf { severity < Severity.OFF && severity >= severities[index] }
        }
    }

/** The severity of [level], one of all [levels], found without a call: on JS reading it is one. */
// Without a loop, for which see countNoRoom.
@Suppress("NOTHING_TO_INLINE")
internal inline fun severityIn(levels: Array<LogLevel>, level: LogLevel): Int = when {
    level === levels[Severity.VERBOSE] -> Severity.VERBOSE
    level === levels[Severity.DEBUG] -> Severity.DEBUG
    level === levels[Severity.INFO] -> Severity.INFO
    level === levels[Severity.WARN] -> Severity.WARN
    level === levels[Severity.ERROR] -> Severity.ERROR
    level === levels[Severity.WTF] -> Severity.WTF
    else -> Severity.OFF
}

/**
 * Counts an entry in each of [counters] from the place [first] on, but for that of its [writer], with no call. On JS a
 * loop makes one now and then too: V8 may look at the stack as it goes round, and throws where that is full.
 */
internal expect inline fun countNoRoom(counters: Array<IntArray?>, first: Int = 0, writer: IntArray? = null)
