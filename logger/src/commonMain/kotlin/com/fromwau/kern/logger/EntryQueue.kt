@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock

/** Entries a worker took from its [EntryQueue] in one go, still counted as queued until [EntryQueue.settle]. */
internal class Batch(
    val entries: List<LogEntry>,
    val firstPosition: Long,
) {
    val size: Int
        get() = entries.size
}

/** What became of a log call's offer. */
internal sealed interface Offered {
    sealed interface Outcome : Offered {
        data object Queued : Outcome

        /** Queued, and the worker found the queue empty before, so it must be woken. */
        data object ForIdleWorker : Outcome

        /** An entry was dropped: this one, or one that made room for it. */
        data object Dropped : Outcome

        /** [Dropped] for want of room, the first since [EntryQueue.takeDropped]. */
        data object DroppedFirst : Outcome
    }

    /** In line for room, which [EntryQueue.awaitRoom] waits for. */
    class Waiting(
        val entry: LogEntry,
        val thread: ParkableThread,
        val max: Duration,
        val takesBefore: Long,
    ) : Offered {
        /** Guarded by the queue's lock. */
        var outcome: Outcome? = null
            private set

        fun goOn(outcome: Outcome) {
            this.outcome = outcome
            thread.unpark()
        }
    }
}

/**
 * What waits for one sink, at most [capacity] entries, in the order they were logged. Past that, [drop] decides which
 * gives way. The worker takes a [Batch] at a time, oldest first, and settles it once it is written or lost.
 *
 * Each level has a line of its own, and each entry its position in the whole, so the oldest entry and the oldest of
 * the least severe are both found by looking at the head of each line.
 *
 * @param onDropped runs for each entry a full or ended queue drops, before a flush or close can see it gone. It runs
 *   under the queue's lock, so it must do no more than count.
 */
internal class EntryQueue(
    private val capacity: Int,
    private val drop: DropPolicy,
    private val onDropped: () -> Unit,
) {
    // Held for a few steps at a time, with nothing else locked under it and nothing of the user's run.
    private val lock = reentrantLock()
    private val lines = Array(LogLevel.entries.size) { Line() }
    private var waiting = 0
    private var newestPosition = 0L

    // Set under lock, cleared without it: every write settles its batch, and the log calls hold the lock often enough.
    private val taken = AtomicReference<Batch?>(null)
    private var isWorkerIdle = false
    private var isEnded = false

    // Log calls waiting for room under DropPolicy.Wait. Room is handed to the first of them as it appears, so while
    // one waits the queue is full.
    private val callers = ArrayDeque<Offered.Waiting>()
    private var takes = 0L

    // A log call waited its whole time and the worker took nothing, so none waits again until it does.
    private var isStuck = false

    private var droppedCount = 0L
    private var droppedFrom = Instant.DISTANT_FUTURE
    private var droppedTo = Instant.DISTANT_PAST

    /** Whether [takeDropped] has something to take, read without the lock since every write asks. */
    @Volatile
    var hasDropped: Boolean = false
        private set

    /** The entries waiting and those taken but not yet settled. */
    val size: Int
        get() = lock.withLock { waiting + (taken.load()?.size ?: 0) }

    /** Where the newest entry queued so far stands, for [isSettled]. */
    val newest: Long
        get() = lock.withLock { newestPosition }

    /** Whether a batch is taken and not yet settled. */
    val isTaken: Boolean
        get() = taken.load() != null

    /** Whether every entry up to the position [target] was written or dropped. */
    fun isSettled(target: Long): Boolean = lock.withLock {
        val oldest = taken.load()?.firstPosition ?: oldestLine()?.first?.position
        oldest == null || oldest > target
    }

    /** How many entries of the batch taken, if it began before the position [target], are not settled. */
    fun unsettled(target: Long): Int = lock.withLock { taken.load()?.takeIf { it.firstPosition <= target }?.size ?: 0 }

    /**
     * Queues [entry], or drops one as [drop] says when the queue is full. Never blocks: under [DropPolicy.Wait] it may
     * return [Offered.Waiting], for [awaitRoom]. An entry [behindOwn], with an earlier one of the same log call in
     * line, always gets in line behind it.
     */
    fun offer(entry: LogEntry, behindOwn: Boolean = false): Offered = lock.withLock {
        if (isEnded) return dropAtEnd(entry)
        if (waiting < capacity) return add(entry)
        if (drop !is DropPolicy.Wait || !behindOwn && (isStuck || !mayWait())) return replaceWith(entry)
        Offered.Waiting(entry, currentParkableThread(), drop.max, takes).also { callers.addLast(it) }
    }

    /** Waits until there is room for [caller], at most its whole time since [start]; past that it drops an entry. */
    fun awaitRoom(caller: Offered.Waiting, start: TimeMark): Offered.Outcome {
        while (true) {
            val left = caller.max - start.elapsedNow()
            lock.withLock {
                caller.outcome?.let { return it }
                if (!left.isPositive() || !mayWait()) {
                    callers.remove(caller)
                    if (!left.isPositive() && takes == caller.takesBefore) isStuck = true
                    return replaceWith(caller.entry)
                }
            }
            caller.thread.park(left)
        }
    }

    /**
     * The oldest entries, up to [limit]; null when none waits, and then the next offer is [Offered.ForIdleWorker].
     * The batch taken before must be settled.
     */
    fun take(limit: Int): Batch? = lock.withLock {
        val oldest = oldestLine()?.removeFirst()
        if (oldest == null) {
            isWorkerIdle = true
            return null
        }
        waiting--
        val entries = if (limit == 1 || waiting == 0) {
            listOf(oldest.entry)
        } else {
            buildList {
                add(oldest.entry)
                while (size < limit) add(removeOldest() ?: break)
            }
        }
        takes++
        isStuck = false
        admitCallers()
        Batch(entries, oldest.position).also { taken.store(it) }
    }

    /** Says [batch] was written or lost. */
    fun settle(batch: Batch) {
        val _ = taken.compareAndSet(batch, null)
    }

    /** Takes every waiting entry out, for a caller that counts them as lost itself. */
    fun drain(): List<LogEntry> = lock.withLock {
        val drained = buildList { while (true) add(removeOldest() ?: break) }
        admitCallers()
        drained
    }

    /**
     * Drops every waiting entry, those of waiting log calls included, and every one offered from now on. Returns how
     * many it dropped.
     */
    fun end(): Int = lock.withLock {
        isEnded = true
        var dropped = 0
        while (true) {
            val _ = dropAtEnd(removeOldest() ?: break)
            dropped++
        }
        while (true) {
            val caller = callers.removeFirstOrNull() ?: break
            caller.goOn(dropAtEnd(caller.entry))
            dropped++
        }
        dropped
    }

    /** What was dropped since the last call, null for nothing. */
    fun takeDropped(): Gap? {
        if (!hasDropped) return null
        return lock.withLock {
            if (droppedCount == 0L) return null
            val dropped = Gap(droppedCount, droppedFrom, droppedTo)
            droppedCount = 0
            droppedFrom = Instant.DISTANT_FUTURE
            droppedTo = Instant.DISTANT_PAST
            hasDropped = false
            dropped
        }
    }

    // Everything below runs under lock.

    private fun add(entry: LogEntry): Offered.Outcome {
        lines[entry.level.severity].addLast(Node(entry, ++newestPosition))
        waiting++
        if (!isWorkerIdle) return Offered.Outcome.Queued
        isWorkerIdle = false
        return Offered.Outcome.ForIdleWorker
    }

    /** Queues [entry] in place of the one [drop] gives up, or drops it when that is the one. */
    private fun replaceWith(entry: LogEntry): Offered.Outcome {
        val gaveWay = when (drop) {
            DropPolicy.Newest -> null
            DropPolicy.Oldest -> oldestLine()
            DropPolicy.LeastSevere, is DropPolicy.Wait ->
                lines.first { it.first != null }.takeIf { it.first!!.entry.level.severity <= entry.level.severity }
        }
        if (gaveWay == null) return countDropped(entry)
        val dropped = gaveWay.removeFirst()
        waiting--
        val _ = add(entry)
        return countDropped(dropped.entry)
    }

    /** Drops [entry] because the queue has ended, which whoever ended it reports. */
    private fun dropAtEnd(entry: LogEntry): Offered.Outcome {
        val _ = countDropped(entry)
        return Offered.Outcome.Dropped
    }

    private fun countDropped(entry: LogEntry): Offered.Outcome {
        droppedCount++
        if (entry.timestamp < droppedFrom) droppedFrom = entry.timestamp
        if (entry.timestamp > droppedTo) droppedTo = entry.timestamp
        hasDropped = true
        onDropped()
        return if (droppedCount == 1L) Offered.Outcome.DroppedFirst else Offered.Outcome.Dropped
    }

    private fun admitCallers() {
        while (waiting < capacity) {
            val caller = callers.removeFirstOrNull() ?: return
            caller.goOn(add(caller.entry))
        }
    }

    private fun removeOldest(): LogEntry? {
        val line = oldestLine() ?: return null
        waiting--
        return line.removeFirst().entry
    }

    private fun oldestLine(): Line? {
        var oldest: Line? = null
        var position = Long.MAX_VALUE
        for (line in lines) {
            val first = line.first ?: continue
            if (first.position < position) {
                oldest = line
                position = first.position
            }
        }
        return oldest
    }

    private class Node(
        val entry: LogEntry,
        val position: Long,
    ) {
        var next: Node? = null
    }

    /** The waiting entries of one level, oldest first. */
    private class Line {
        var first: Node? = null
            private set
        private var last: Node? = null

        fun addLast(node: Node) {
            val before = last
            if (before == null) first = node else before.next = node
            last = node
        }

        fun removeFirst(): Node {
            val removed = first!!
            first = removed.next
            if (first == null) last = null
            // A removed node the garbage collector promoted would otherwise keep every later one alive.
            removed.next = null
            return removed
        }
    }
}

/** The full queues one log call waits for, all at once: at most the longest [DropPolicy.Wait.max] among them. */
internal class WaitsForRoom {
    private class Wait(val sink: InstalledSink, val caller: Offered.Waiting)

    private val waits = mutableListOf<Wait>()

    fun add(sink: InstalledSink, caller: Offered.Waiting) {
        waits += Wait(sink, caller)
    }

    fun isWaitingFor(sink: InstalledSink): Boolean = waits.any { it.sink === sink }

    fun await() {
        val start = TimeSource.Monotonic.markNow()
        // The shortest first, so none ends late behind a longer one. Those of one sink keep their order.
        waits.sortBy { it.caller.max }
        waits.forEach { it.sink.awaitRoom(it.caller, start) }
    }
}

/**
 * Whether the calling log call may wait for a sink: not where threads cannot wait or this one is interrupted, and not
 * where the sink may be waiting for this thread, inside a sink's call or holding one of the logger's locks.
 */
private fun mayWait(): Boolean = currentWriter == null && !holdsLoggerLock && threadMayWait()

/** Runs [block], which holds a lock of the logger's, with no log call from inside it waiting for room in a queue. */
internal inline fun <T> withoutWaitingForRoom(block: () -> T): T {
    val before = holdsLoggerLock
    holdsLoggerLock = true
    try {
        return block()
    } finally {
        holdsLoggerLock = before
    }
}
