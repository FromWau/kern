package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * How many entries one sink lost to each [DropCause], and what of its losses its warnings have yet to tell of. Guarded
 * by the sink's lock.
 */
internal class Losses {
    private val byCause = LongArray(DropCause.entries.size)

    /** Whether a count here may be wrong. Never set back, as nobody can say any more what was missed. */
    var isCountBroken: Boolean = false

    /** Whether log calls that had no room may have lost it entries too. */
    var hadNoRoom: Boolean = false
        private set

    // How many of all lost entries the warnings that were written told of. The counters themselves only grow.
    private var told = 0L

    // When the first and the last were logged of the entries lost since the last warning was made; null for none.
    private var lostFrom: Instant? = null
    private var lostTo: Instant? = null

    // Whether a log call had no room since the last warning was made.
    private var isNoRoomUntold = false

    // Whether a warning that was written told that the count is broken.
    private var isBreakTold = false

    // The last warning made, until it is known to be written: the next one tells of its entries too.
    private var unwritten: Untold? = null

    val total: Long
        get() = byCause.sum()

    operator fun get(cause: DropCause): Long = byCause[cause.ordinal]

    /**
     * Runs [change], which counts entries and takes them from where they were, with the count as broken meanwhile. It
     * stays so where [change] does not get to its end, which a full JVM heap can do with no `catch` run. What may fail
     * for an ordinary reason comes before this, or the count is broken for nothing.
     */
    inline fun counting(change: () -> Unit) {
        val before = isCountBroken
        isCountBroken = true
        change()
        isCountBroken = before
    }

    // None of the counts makes an object, not even an iterator, which a full heap has no room for.

    /** Counts [entries]. To be called in [counting]. */
    fun count(cause: DropCause, entries: List<LogEntry>) {
        for (index in entries.indices) {
            val at = entries[index].timestamp
            widen(at, at)
        }
        byCause[cause.ordinal] += entries.size.toLong()
    }

    /** Counts [count] entries logged between [from] and [to]. To be called in [counting]. */
    fun count(cause: DropCause, count: Long, from: Instant, to: Instant) {
        if (count == 0L) return
        widen(from, to)
        byCause[cause.ordinal] += count
    }

    /** Notes that a log call had no room, which may have lost the sink its entry. */
    fun noteNoRoom() {
        hadNoRoom = true
        isNoRoomUntold = true
    }

    private fun widen(from: Instant, to: Instant) {
        val first = lostFrom
        val last = lostTo
        if (first == null || from < first) lostFrom = from
        if (last == null || to > last) lostTo = to
    }

    /**
     * What a warning written now has to tell; null for nothing. The same again, and more, until [written] says so.
     *
     * @param isCountBroken whether this count or that of the sink's queue is.
     */
    fun toTell(isCountBroken: Boolean): Untold? {
        val before = unwritten
        val counted = newlyCounted(before?.counted)
        val hasNoRoomToTell = isNoRoomUntold || before?.hadNoRoom == true
        // Once told, it is for the entries counted since alone.
        val hasBreakToTell = isCountBroken && (counted != null || !isBreakTold)
        if (counted == null && !hasNoRoomToTell && !hasBreakToTell) return null
        val untold = Untold(counted, hasNoRoomToTell, hasBreakToTell)
        lostFrom = null
        lostTo = null
        isNoRoomUntold = false
        unwritten = untold
        return untold
    }

    /** The entries no warning that was written told of, those [before] that one failed to tell of included. */
    private fun newlyCounted(before: Gap?): Gap? {
        val count = total - told
        val from = lostFrom ?: before?.from
        val to = lostTo ?: before?.to
        if (count == 0L || from == null || to == null) return null
        return Gap(count, minOf(from, before?.from ?: from), maxOf(to, before?.to ?: to))
    }

    /** Says that a warning which told of [untold] was written. */
    fun written(untold: Untold) {
        told += untold.counted?.count ?: 0L
        if (untold.isCountBroken) isBreakTold = true
        if (unwritten === untold) unwritten = null
    }

    /**
     * Says that a warning logged at [at] counted as written and was not. It told of [count] entries, null for one
     * without a number, and whether there may be more, by [hadNoRoom].
     */
    fun notWritten(count: Long?, hadNoRoom: Boolean, at: Instant) {
        if (count != null) {
            widen(at, at)
            told = (told - count).coerceAtLeast(0)
        } else {
            isBreakTold = false
        }
        if (hadNoRoom) isNoRoomUntold = true
    }

    /** The counters as [SinkHealth.droppedBy] shows them. */
    fun toMap(): Map<DropCause, Long> = DropCause.entries.filter { this[it] > 0 }.associateWith { this[it] }
}
