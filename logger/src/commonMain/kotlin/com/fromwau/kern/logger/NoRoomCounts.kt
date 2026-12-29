package com.fromwau.kern.logger

import kotlin.concurrent.Volatile

/**
 * How many entries had no room, for the sinks of one config. A log call that finds the stack full adds to it with
 * [countNoRoom], which takes no call and no loop, as on JS either may throw on so full a stack. So it counts an entry
 * once for all the sinks that miss it, and [lostTo] works out what that means for each.
 *
 * Two threads that count at the same moment may count as one, which is accepted.
 *
 * @param leastSevere the levels the sinks take for any tag, for an entry nothing is known of but its level.
 * @param all every [SinkLevels] of the config, [leastSevere] included.
 */
internal class NoRoomCounts(private val leastSevere: SinkLevels, private val all: List<SinkLevels>) {
    /**
     * How many there are in all, then how many of each level, from [noRoomCell] on, of entries nothing else is known
     * of, and then those of each [SinkLevels.noRoomRow] by the place of the first sink that missed the entry.
     */
    val cells = IntArray(all.last().endOfRows)

    /** Whether no log call sends to this config any more. */
    @Volatile
    var isFinal: Boolean = false

    /** How many entries the sink at [place] missed. */
    fun lostTo(place: Int): Int {
        var lost = 0
        for (severity in 0..<Severity.OFF) {
            if (severity >= leastSevere.severities[place]) lost += cells[noRoomCell(severity)]
            for (levels in all) {
                if (severity >= levels.severities[place]) lost += levels.lostTo(place, severity)
            }
        }
        return lost
    }

    private fun SinkLevels.lostTo(place: Int, severity: Int): Int {
        var lost = 0
        for (writer in -1..severities.lastIndex) {
            if (writer == place) continue
            val row = noRoomRow(severity, writer)
            for (first in 0..place) lost += cells[row + first]
        }
        return lost
    }
}

/** Where [NoRoomCounts.cells] counts the entries of the level [severity] that nothing else is known of. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun noRoomCell(severity: Int): Int = 1 + severity

/** The first of [NoRoomCounts.cells] behind those of [noRoomCell]. */
internal const val NO_ROOM_ROWS = 1 + Severity.OFF + 1

/** Counts an entry in [cell] of the [NoRoomCounts.cells], with no call. */
// Written out, as ++ takes a variable more, which makes the frame of every log function larger.
@Suppress("NOTHING_TO_INLINE", "ReplaceWithOperatorAssignment")
internal inline fun countNoRoom(cells: IntArray, cell: Int) {
    cells[cell] = cells[cell] + 1
    // After it, so that whoever sees this one change sees the other too.
    cells[0] = cells[0] + 1
}

/**
 * How many entries had no room on their way to one sink, in all the configs it was in. Guarded by the sink's lock, but
 * for the numbers themselves.
 *
 * @param atQueue one number: the entries that had none once the sink's own queue was to take them.
 */
internal class NoRoomOfSink(private val atQueue: IntArray) {
    // The configs that may still count, the one in force last.
    private var configs = emptyList<InConfig>()

    // What those before them counted.
    private var earlier = 0

    val total: Int
        get() = atQueue[0] + earlier + configs.sumOf { it.lost() }

    /** Counts what [counts] has for the sink at [place] too, which is to take the place of [inForce]. */
    fun follow(counts: NoRoomCounts, place: Int, inForce: NoRoomCounts) {
        // Behind the one in force are those of a configure that broke off, which nothing ever counted in.
        val used = configs.take(configs.indexOfFirst { it.counts === inForce } + 1)
        (val over = first, val going = second) = used.partition { it.counts.isFinal }
        val next = going + InConfig(counts, place)
        val sum = earlier + over.sumOf { it.lost() }
        // Plain fields, as nothing may fail once one of them has changed.
        configs = next
        earlier = sum
    }

    private class InConfig(val counts: NoRoomCounts, private val place: Int) {
        // Kept, as every write of the sink looks here.
        private var seen = 0
        private var lost = 0

        fun lost(): Int {
            val all = counts.cells[0]
            if (all != seen) {
                lost = counts.lostTo(place)
                seen = all
            }
            return lost
        }
    }
}

/** The severity of [level], one of all [levels], found without a call: on JS reading it is one. */
// Without a loop, for which see NoRoomCounts.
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
