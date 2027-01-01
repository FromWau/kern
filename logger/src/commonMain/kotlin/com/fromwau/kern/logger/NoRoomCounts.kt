package com.fromwau.kern.logger

import kotlin.concurrent.Volatile

/**
 * How many entries had no room, for the sinks of one config. A log call that finds the stack full adds to it with
 * [countNoRoom], which takes no call and no loop, as on JS either may throw on so full a stack. So it counts an entry
 * once for all the sinks that miss it, and [lostTo] works out what that means for each.
 *
 * Two threads that count at the same moment may count as one, which is accepted.
 *
 * @param leastSevere the least severe level each sink takes for any tag. An entry counts by that alone, so a sink that
 *   takes the level for other tags only, or that logged the entry itself, counts one too many.
 */
internal class NoRoomCounts(private val leastSevere: SinkLevels) {
    /** How many there are in all, and from there on how many at each [noRoomCell]. */
    val cells = IntArray(noRoomCell(Severity.VERBOSE, first = leastSevere.severities.size + 1))

    /** Whether no log call sends to this config any more. */
    @Volatile
    var isFinal: Boolean = false

    /** How many entries the sink at [place] missed. */
    fun lostTo(place: Int): Int {
        var lost = 0
        for (severity in leastSevere.severities[place]..<Severity.OFF) {
            for (first in 0..place) lost += cells[noRoomCell(severity, first)]
        }
        return lost
    }
}

/** Where [NoRoomCounts.cells] counts the entries of the level [severity] that every sink missed. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun noRoomCell(severity: Int): Int = 1 + severity

/**
 * The same for entries that the sink at the place [first] and those after it missed, the place behind the last one
 * included. To be asked for while there is room, as on JS a multiplication is a call.
 */
internal fun noRoomCell(severity: Int, first: Int): Int = noRoomCell(severity) + first * (Severity.OFF + 1)

/** Counts an entry in [cell] of the [NoRoomCounts.cells], with no call. */
// Written out, as ++ takes a variable more, which makes the frame of every log function larger.
@Suppress("NOTHING_TO_INLINE", "ReplaceWithOperatorAssignment")
internal inline fun countNoRoom(cells: IntArray, cell: Int) {
    cells[cell] = cells[cell] + 1
    // After it, so that whoever sees this one change sees the other too.
    cells[0] = cells[0] + 1
}

/**
 * What a log call still owes, so that an entry a queue took is not counted as lost when a full heap ends the calls in
 * between without their `catch`: the [NoRoomCounts.cells] it counts in, then two numbers, the cell to count now and the
 * one that takes its place once the sink asked has the entry. That sink's queue moves it on, in the same step in which
 * it takes the entry. Arrays, as on JS a look at a property of an object from another file is a call.
 */
internal typealias Owed = Array<IntArray>

/** In [Owed], that no sink was asked: the config in force counts it. */
internal const val OWED_TO_ALL = -1

/** In [Owed], that nothing is left to count. */
internal const val OWED_TO_NONE = 0

internal fun owedToAll(cells: IntArray): Owed = arrayOf(cells, intArrayOf(OWED_TO_ALL, OWED_TO_NONE))

/** Says in [at], the numbers of an [Owed], that the sink asked has the entry. With no call, as a part of taking it. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun settled(at: IntArray) {
    at[0] = at[1]
}

/** Counts what a log call that broke off still [owed], in [cell] of [inForce] where no sink was asked, with no call. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun countOwed(owed: Owed?, inForce: IntArray, cell: Int) {
    val at = if (owed == null) OWED_TO_ALL else owed[1][0]
    // Once in the code, as the JVM inlines no log function that gets too large into the app's.
    if (at != OWED_TO_NONE) {
        countNoRoom(if (owed == null || at == OWED_TO_ALL) inForce else owed[0], if (at == OWED_TO_ALL) cell else at)
    }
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
