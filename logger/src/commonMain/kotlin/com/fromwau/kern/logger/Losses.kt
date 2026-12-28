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

    // When the entries were logged that were lost since the last warning was made; null for none.
    private var span: Span? = null

    // The last warning made, until it is known to be written: the next one tells of its entries too.
    private var unwritten: Gap? = null

    val total: Long
        get() = byCause.sum()

    operator fun get(cause: DropCause): Long = byCause[cause.ordinal]

    fun count(cause: DropCause, entries: List<LogEntry>) {
        if (entries.isEmpty()) return
        byCause[cause.ordinal] += entries.size.toLong()
        span = entries.fold(span) { span, entry -> Span(entry.timestamp, entry.timestamp).plus(span) }
    }

    /** Counts [count] entries logged between [from] and [to]. */
    fun count(cause: DropCause, count: Long, from: Instant, to: Instant) {
        if (count == 0L) return
        byCause[cause.ordinal] += count
        span = Span(from, to).plus(span)
    }

    /** What a warning written now has to tell; null for nothing. The same again, and more, until [written] says so. */
    fun toTell(): Gap? {
        val count = total - told
        val lost = Span.of(unwritten).let { span?.plus(it) ?: it }
        if (count == 0L || lost == null) return null
        span = null
        return Gap(count, lost.from, lost.to).also { unwritten = it }
    }

    /** Says that a warning which told of [gap] was written. */
    fun written(gap: Gap) {
        told += gap.count
        if (unwritten === gap) unwritten = null
    }

    /** Says that a warning about [count] entries, logged at [at], counted as written and was not. */
    fun notWritten(count: Long, at: Instant) {
        told = (told - count).coerceAtLeast(0)
        span = Span(at, at).plus(span)
    }

    /** The counters as [SinkHealth.droppedBy] shows them. */
    fun toMap(): Map<DropCause, Long> = DropCause.entries.filter { this[it] > 0 }.associateWith { this[it] }

    private class Span(val from: Instant, val to: Instant) {
        fun plus(other: Span?): Span =
            if (other == null) this else Span(minOf(from, other.from), maxOf(to, other.to))

        companion object {
            fun of(gap: Gap?): Span? = gap?.let { Span(it.from, it.to) }
        }
    }
}
