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

/** Counts an entry in each of [counters] from the place [first] on, but for that of its [writer]. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun countNoRoom(counters: Array<IntArray?>, first: Int = 0, writer: IntArray? = null) {
    var index = first
    while (index < counters.size) {
        val counter = counters[index]
        if (counter != null && counter !== writer) counter[0]++
        index++
    }
}
