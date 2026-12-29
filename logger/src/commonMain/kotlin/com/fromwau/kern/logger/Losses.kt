package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * How many entries one sink lost to each [DropCause], and how many of them its warnings have yet to tell of. Guarded by
 * the sink's lock.
 */
internal class Losses {
    /** How many entries were lost to each cause, by its ordinal. What [with] gives is put in here. */
    val byCause = LongArray(DropCause.entries.size)

    // How many of all lost entries the warnings that were written told of. The counters themselves only grow.
    private var told = 0L

    // When the first and the last were logged of the entries lost since the last warning was made; null for none.
    private var lostFrom: Instant? = null
    private var lostTo: Instant? = null

    // The last warning made, until it is known to be written: the next one tells of its entries too.
    private var unwritten: Gap? = null

    val total: Long
        get() = byCause.sum()

    operator fun get(cause: DropCause): Long = byCause[cause.ordinal]

    // None of the counts makes an object on a full heap, not even an iterator, and the number itself is the last thing
    // each changes: one that failed halfway would lose entries or count them again.

    /**
     * How many entries were lost to [cause] once [entries] are too, for the caller to put in [byCause] when nothing
     * may fail any more.
     */
    fun with(cause: DropCause, entries: List<LogEntry>): Long {
        for (index in entries.indices) {
            val at = entries[index].timestamp
            widen(at, at)
        }
        return byCause[cause.ordinal] + entries.size
    }

    fun count(cause: DropCause, entries: List<LogEntry>) {
        byCause[cause.ordinal] = with(cause, entries)
    }

    /** Counts what a queue dropped as it was full, and what as it had ended, all logged between [from] and [to]. */
    fun countDropped(full: Long, atEnd: Long, from: Instant, to: Instant) {
        val byFull = DropCause.QUEUE_FULL.ordinal
        val byEnd = DropCause.CLOSED.ordinal
        val inAllFull = byCause[byFull] + full
        val inAllAtEnd = byCause[byEnd] + atEnd
        widen(from, to)
        byCause[byFull] = inAllFull
        byCause[byEnd] = inAllAtEnd
    }

    /** Counts [count] entries logged between [from] and [to]. */
    fun count(cause: DropCause, count: Long, from: Instant, to: Instant) {
        if (count == 0L) return
        widen(from, to)
        byCause[cause.ordinal] += count
    }

    private fun widen(from: Instant, to: Instant) {
        val first = lostFrom
        val last = lostTo
        if (first == null || from < first) lostFrom = from
        if (last == null || to > last) lostTo = to
    }

    /** What a warning written now has to tell; null for nothing. The same again, and more, until [written] says so. */
    fun toTell(): Gap? {
        val count = total - told
        val before = unwritten
        val from = lostFrom ?: before?.from
        val to = lostTo ?: before?.to
        if (count == 0L || from == null || to == null) return null
        val gap = Gap(count, minOf(from, before?.from ?: from), maxOf(to, before?.to ?: to))
        lostFrom = null
        lostTo = null
        unwritten = gap
        return gap
    }

    /** Says that a warning which told of [gap] was written. */
    fun written(gap: Gap) {
        told += gap.count
        if (unwritten === gap) unwritten = null
    }

    /** Says that a warning about [count] entries, logged at [at], counted as written and was not. */
    fun notWritten(count: Long, at: Instant) {
        widen(at, at)
        told = (told - count).coerceAtLeast(0)
    }

    /** The counters as [SinkHealth.droppedBy] shows them. */
    fun toMap(): Map<DropCause, Long> = DropCause.entries.filter { this[it] > 0 }.associateWith { this[it] }
}
