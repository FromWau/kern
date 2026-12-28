package com.fromwau.kern.logger

import kotlin.time.Instant

/**
 * How many entries one sink lost to each [DropCause], and how many of them its warnings have yet to tell of. Guarded by
 * the sink's lock.
 */
internal class Losses {
    private val byCause = LongArray(DropCause.entries.size)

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

    // On a full heap neither count makes an object, not even an iterator: one that failed halfway would lose entries or
    // count them again.
    fun count(cause: DropCause, entries: List<LogEntry>) {
        for (index in entries.indices) {
            val at = entries[index].timestamp
            widen(at, at)
        }
        byCause[cause.ordinal] += entries.size.toLong()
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
        told = (told - count).coerceAtLeast(0)
        widen(at, at)
    }

    /** The counters as [SinkHealth.droppedBy] shows them. */
    fun toMap(): Map<DropCause, Long> = DropCause.entries.filter { this[it] > 0 }.associateWith { this[it] }
}
