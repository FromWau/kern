@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Entries a worker took from its [EntryQueue] in one go, still counted as queued until [EntryQueue.settle]. */
internal class Batch(
    entries: List<LogEntry>,
    var firstPosition: Long,
) {
    private val current = AtomicReference(entries)

    /** What the sink is to write of it, and what is lost with it: fewer once the sink's transform left some out. */
    val entries: List<LogEntry>
        get() = current.load()

    /** Whether they are what every write hands the sink from now on, which may know them by identity. */
    var isTransformed: Boolean = false
        private set

    /** How many closes had given up on the queue when these left it, or left their last wait for a retry. */
    var abandonsBefore: Long = 0

    /** When a write that failed is tried again. Kept here, as another worker may take over the wait for it. */
    var retryAt: TimeMark? = null

    /** The sink's wakes before the write that failed: one since then ends the wait for its retry. */
    var wakesBefore: Long = 0

    /** Which entries the sink's last call says it did not take, none once it wrote them; null for all of them. */
    private val refused = AtomicReference<List<LogEntry>?>(null)

    /** Whether a close dropped them before the call that was to write them. */
    var isLostToClose: Boolean = false

    val size: Int
        get() = entries.size

    /** To call before the sink gets them, so that a worker that fails from here on loses them all. */
    fun beginTry() = refused.store(null)

    /**
     * Notes what the sink said of them right after its call, with [error] or null once it wrote them, so a worker that
     * fails before it settles them loses only what the sink did not take.
     */
    fun answered(error: SinkError?) = refused.store(
        when (error) {
            null -> emptyList()
            is SinkError.Rejected -> error.entries
            else -> null
        },
    )

    /** What is lost of them when nothing tries to write them again. */
    fun notTaken(): List<LogEntry> {
        val refused = refused.load() ?: return entries
        return if (refused.isEmpty()) refused else entries.filter { it.isIn(refused) }
    }

    fun transformedTo(entries: List<LogEntry>) {
        current.store(entries)
        isTransformed = true
    }
}

/** Whether it is one of [entries] itself: comparing them would run the app's code, that of a field's value. */
internal fun LogEntry.isIn(entries: List<LogEntry>): Boolean = entries.any { it === this }

/**
 * This answer of a call that was given [entries], with a list of its own of those it names. The sink's list may change
 * or throw once the call is over, as one over a cleared buffer does, and no code of the app's runs under a lock. One
 * that cannot be read names them all: none may go out twice, and all are counted.
 */
internal fun SinkError?.answerTo(entries: List<LogEntry>): SinkError? {
    // Of anything, as an unchecked cast may have put something else in it, and on Wasm a cast of that ends the program.
    val named: List<Any?> = (this as? SinkError.Rejected)?.entries ?: return this
    val read = try {
        val own = named.toList()
        entries.filter { entry -> own.any { it === entry } }
    } catch (_: Throwable) {
        entries
    }
    return copy(entries = read)
}

/** What became of a log call's offer. */
internal sealed interface Offered {
    sealed interface Outcome : Offered {
        data object Queued : Outcome

        /** Queued, and the worker waits for this one or for as many as there are now, so it must be woken. */
        data object ForIdleWorker : Outcome

        /** An entry was dropped: this one, or one that made room for it. */
        data object Dropped : Outcome

        /** [Dropped] for want of room, the first since [EntryQueue.takeDropped]. */
        data object DroppedFirst : Outcome

        /** This entry was dropped because the queue has ended. */
        data object DroppedAtEnd : Outcome
    }

    /** In line for room, which [EntryQueue.awaitRoom] waits for. */
    class Waiting(
        val node: EntryQueue.Node,
        val thread: ParkableThread,
        val max: Duration,
        val takesBefore: Long,
    ) : Offered {
        /** Guarded by the queue's lock. */
        var outcome: Outcome? = null
            private set

        /** When the entry was logged. */
        val time: Instant
            get() = node.entry.timestamp

        /** Whether the wait ended without room, and the entry is not in line any more. */
        var isOutOfLine: Boolean = false

        /** Whether the entry left the line and is neither queued nor counted as dropped, as that failed. */
        val isLost: Boolean
            get() = isOutOfLine && outcome == null

        fun endWith(outcome: Outcome) {
            this.outcome = outcome
        }

        fun goOn(outcome: Outcome) {
            endWith(outcome)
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
 * @param onTaking runs for each entry the worker or a close takes, before any leaves the queue, for a test to throw in.
 */
internal class EntryQueue(
    private val capacity: Int,
    private val drop: DropPolicy,
    private val onDropped: () -> Unit,
    private val onTaking: () -> Unit = {},
) {
    // Held for a few steps at a time, with nothing else locked under it and nothing of the user's run. What each entry
    // needs is made before: on native the collector may stop a thread as it makes an object, and every other would wait
    // for that too.
    private val lock = QueueLock()
    private val lines = Array(LogLevel.entries.size) { Line() }
    private var waiting = 0
    private var newestPosition = 0L

    // Set under lock, cleared without it: every write settles its batch, and the log calls hold the lock often enough.
    private val taken = AtomicReference<Batch?>(null)

    // How many must wait for an offer to wake the worker: one once it found none, a batch while it gathers one,
    // twice as many each time it was asked to wake and has taken none, and zero while it runs.
    private var wakesAt = 0
    private var isEnded = false

    // Log calls waiting for room under DropPolicy.Wait. Room is handed to the first of them as it appears, so while
    // one waits the queue is full.
    private val callers = ArrayDeque<Offered.Waiting>()

    // Where findOldest stands in each line, only while it runs.
    private val cursors = arrayOfNulls<Node>(lines.size)
    private var takes = 0L

    // A log call waited its whole time and the worker took nothing, so none waits again until it does.
    private var isStuck = false

    private var droppedCount = 0L
    private var droppedAtEnd = 0L

    /**
     * How many of what [takeDropped] last took were dropped because the queue has ended, not because it was full. For
     * its caller alone; beside its result, as an object for both could fail on a full heap.
     */
    var takenAtEnd = 0L
        private set

    // Kept, as each read of the constants makes a new one, which a full heap fails.
    private val distantFuture = Instant.DISTANT_FUTURE
    private val distantPast = Instant.DISTANT_PAST
    private var droppedFrom = distantFuture
    private var droppedTo = distantPast

    /** Whether [takeDropped] has something to take, read without the lock since every write asks. */
    val hasDropped = AtomicBoolean(false)

    /** The entries waiting and those taken but not yet settled. */
    val size: Int
        get() = lock.withLock { waiting + (taken.load()?.size ?: 0) }

    /** How many log calls wait for room. */
    val waitingCalls: Int
        get() = lock.withLock { callers.size }

    /** Where the newest entry queued so far stands, for [isSettled]. */
    val newest: Long
        get() = lock.withLock { newestPosition }

    /** What waits, without the batch taken. */
    val view: QueueView
        get() = lock.withLock { QueueView(oldestLine()?.first?.position, newestPosition) }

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
     * line, always gets in line behind it; any other may get in line only where this thread and the caller's [mayWait]
     * allow it. [sent] moves on once the entry is queued, in line or counted as dropped.
     */
    fun offer(entry: LogEntry, behindOwn: Boolean = false, mayWait: Boolean = true, sent: Sent? = null): Offered {
        val node = Node(entry)
        return lock.withLock {
            val offered = place(node, behindOwn, mayWait)
            if (sent != null) sent.next++
            offered
        }
    }

    /**
     * Waits until there is room for [caller], at most its whole time since [start]; past that it drops an entry. An
     * interrupt (JVM) does not end the wait and is set again after it.
     */
    fun awaitRoom(caller: Offered.Waiting, start: TimeMark): Offered.Outcome {
        var isInterrupted = false
        try {
            while (true) {
                val left = caller.max - start.elapsedNow()
                lock.withLock {
                    caller.outcome?.let { return it }
                    if (!left.isPositive() || !callerMayWait()) {
                        if (!left.isPositive()) {
                            if (takes == caller.takesBefore) isStuck = true
                            endWaitsAheadOf(caller)
                        }
                        return outOfLine(caller)
                    }
                }
                caller.thread.park(left)
                // An interrupted thread does not park.
                if (takeInterrupt()) isInterrupted = true
            }
        } finally {
            if (isInterrupted) interruptAgain()
        }
    }

    /**
     * Takes [caller], whose log call cannot wait, out of line and queues its entry in place of another, so no later one
     * of its thread passes it. Null where it is out of line already. Makes no object, as the heap may be full.
     */
    fun leaveLine(caller: Offered.Waiting): Offered.Outcome? = lock.withLock {
        if (caller.isOutOfLine) null else caller.outcome ?: outOfLine(caller)
    }

    /** Whether no entry waits. The next offer is then [Offered.ForIdleWorker]. */
    fun isIdle(): Boolean = lock.withLock {
        if (waiting > 0) return false
        wakesAt = 1
        true
    }

    /**
     * Whether some entries wait, but fewer than [batch] and than a full queue holds. The offer that makes them as many
     * is then [Offered.ForIdleWorker].
     */
    fun isGathering(batch: Int): Boolean = lock.withLock {
        val enough = minOf(batch, capacity)
        val isGathering = waiting in 1..<enough
        wakesAt = if (isGathering) enough else 0
        isGathering
    }

    /**
     * The oldest entries, up to [limit]; null when none waits, and then the next offer is [Offered.ForIdleWorker].
     * The batch taken before must be settled.
     */
    fun take(limit: Int): Batch? {
        // Most sinks take one at a time, which needs no look through every line.
        val single = if (limit == 1) Single() else null
        return lock.withLock { takeInto(single, limit) }
    }

    private fun takeInto(single: Single?, limit: Int): Batch? {
        val line = oldestLine()
        val oldest = line?.first
        if (oldest == null) {
            wakesAt = 1
            return null
        }
        wakesAt = 0
        // Whatever may fail for want of memory comes before anything leaves the queue.
        val batch: Batch
        if (single != null) {
            onTaking()
            batch = single.filledWith(oldest)
            val _ = line.removeFirst()
            waiting--
        } else {
            batch = Batch(findOldest(minOf(limit, waiting)), oldest.position)
            removeUpToCursors(batch.size)
        }
        taken.store(batch)
        takes++
        isStuck = false
        admitCallers()
        return batch
    }

    /** Says [batch] was written or lost. */
    fun settle(batch: Batch) {
        val _ = taken.compareAndSet(batch, null)
    }

    /** The batch taken last, if it is not settled. */
    val unsettledBatch: Batch?
        get() = taken.load()

    /** Takes every waiting entry out once [count] has counted them as lost; one that throws leaves them all. */
    fun drain(count: (List<LogEntry>) -> Unit) {
        lock.withLock {
            val drained = findOldest(waiting)
            count(drained)
            removeUpToCursors(drained.size)
            admitCallers()
        }
    }

    /** Drops every entry offered from now on as after [end], but keeps those waiting and those of waiting log calls. */
    fun refuse() = lock.withLock { isEnded = true }

    /**
     * Drops every waiting entry, those of waiting log calls included, and every one offered from now on. Returns how
     * many it dropped.
     */
    fun end(): Int = lock.withLock {
        isEnded = true
        var dropped = 0
        while (true) {
            val line = oldestLine() ?: break
            val _ = dropAtEnd(line.first!!.entry)
            val _ = line.removeFirst()
            waiting--
            dropped++
        }
        while (true) {
            val caller = callers.firstOrNull() ?: break
            val outcome = dropAtEnd(caller.node.entry)
            val _ = callers.removeFirst()
            caller.goOn(outcome)
            dropped++
        }
        dropped
    }

    /** What was dropped since the last call, with [before]; null for nothing. Takes nothing where it throws. */
    fun takeDropped(before: Gap? = null): Gap? {
        if (!hasDropped.load()) return null
        return lock.withLock {
            val dropped = if (droppedCount == 0L) null else Gap(droppedCount, droppedFrom, droppedTo).plus(before)
            // Before the fields, as nothing may fail once one of them has changed.
            hasDropped.store(false)
            droppedCount = 0
            takenAtEnd = droppedAtEnd
            droppedAtEnd = 0
            droppedFrom = distantFuture
            droppedTo = distantPast
            dropped
        }
    }

    // Everything below runs under lock.

    private fun place(node: Node, behindOwn: Boolean, mayWait: Boolean): Offered {
        if (isEnded) return dropAtEnd(node.entry)
        if (waiting < capacity) return add(node)
        val getsInLine = behindOwn || !isStuck && mayWait && callerMayWait()
        if (drop !is DropPolicy.Wait || !getsInLine) return replaceWith(node)
        return Offered.Waiting(node, currentParkableThread(), drop.max, takes).also { callers.addLast(it) }
    }

    /**
     * Ends the wait of whoever got in line before [caller], whose time is over: all may wait equally long, so theirs is
     * over too. One still in line may be of a log call that a full heap ended, which nobody else ends.
     */
    private fun endWaitsAheadOf(caller: Offered.Waiting) {
        while (true) {
            val ahead = callers.first()
            if (ahead === caller) return
            val outcome = replaceWith(ahead.node)
            val _ = callers.removeFirst()
            ahead.goOn(outcome)
        }
    }

    private fun outOfLine(caller: Offered.Waiting): Offered.Outcome {
        callers.remove(caller)
        caller.isOutOfLine = true
        return replaceWith(caller.node).also { caller.endWith(it) }
    }

    private fun add(node: Node): Offered.Outcome {
        node.position = newestPosition + 1
        lines[node.entry.level.severity].addLast(node)
        newestPosition++
        waiting++
        if (wakesAt == 0 || waiting < wakesAt) return Offered.Outcome.Queued
        // Asked for again once twice as many wait, as a full heap can end the call that was to wake it.
        wakesAt = waiting * 2
        return Offered.Outcome.ForIdleWorker
    }

    /** Queues [node] in place of the one [drop] gives up, or drops it when that is the one. */
    private fun replaceWith(node: Node): Offered.Outcome {
        val entry = node.entry
        val gaveWay = when (drop) {
            DropPolicy.Newest -> null
            DropPolicy.Oldest -> oldestLine()
            DropPolicy.LeastSevere, is DropPolicy.Wait ->
                lines.first { it.first != null }.takeIf { it.first!!.entry.level.severity <= entry.level.severity }
        }
        if (gaveWay == null) return countDropped(entry)
        // Counted while still queued, so where counting fails it is not lost.
        val outcome = countDropped(gaveWay.first!!.entry)
        val _ = gaveWay.removeFirst()
        waiting--
        val _ = add(node)
        return outcome
    }

    /** Drops [entry] because the queue has ended, which whoever ended it reports. */
    private fun dropAtEnd(entry: LogEntry): Offered.Outcome {
        val _ = countDropped(entry)
        droppedAtEnd++
        return Offered.Outcome.DroppedAtEnd
    }

    private fun countDropped(entry: LogEntry): Offered.Outcome {
        // Before the count, as nothing may fail once that has changed. Without one [takeDropped] finds nothing.
        hasDropped.store(true)
        val from = minOf(entry.timestamp, droppedFrom)
        val to = maxOf(entry.timestamp, droppedTo)
        onDropped()
        droppedCount++
        droppedFrom = from
        droppedTo = to
        return if (droppedCount == 1L) Offered.Outcome.DroppedFirst else Offered.Outcome.Dropped
    }

    private fun admitCallers() {
        while (waiting < capacity) {
            val caller = callers.firstOrNull() ?: return
            val outcome = add(caller.node)
            val _ = callers.removeFirst()
            caller.goOn(outcome)
        }
    }

    /** The [count] oldest entries, which stay queued until [removeUpToCursors]. */
    private fun findOldest(count: Int): List<LogEntry> {
        lines.forEachIndexed { index, line -> cursors[index] = line.first }
        return List(count) {
            onTaking()
            var next = 0
            for (index in cursors.indices) {
                val node = cursors[index] ?: continue
                if (node.position < (cursors[next]?.position ?: Long.MAX_VALUE)) next = index
            }
            val node = cursors[next]!!
            cursors[next] = node.next
            node.entry
        }
    }

    /** Takes the [count] entries out that [findOldest] just found. */
    private fun removeUpToCursors(count: Int) {
        lines.forEachIndexed { index, line ->
            line.removeUpTo(cursors[index])
            cursors[index] = null
        }
        waiting -= count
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

    /** An entry's place in its line. */
    class Node(
        val entry: LogEntry,
    ) {
        /** Set as it is queued. */
        var position: Long = 0
        var next: Node? = null
    }

    /** A batch of one, made before its entry is known. */
    private class Single {
        private val place = arrayOfNulls<LogEntry>(1)

        // Nobody sees it before it is filled.
        @Suppress("UNCHECKED_CAST")
        private val batch = Batch(place.asList() as List<LogEntry>, firstPosition = 0)

        fun filledWith(node: Node): Batch {
            place[0] = node.entry
            batch.firstPosition = node.position
            return batch
        }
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

        fun removeUpTo(node: Node?) {
            while (first !== node) {
                val _ = removeFirst()
            }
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
    private class Wait(val runner: SinkRunner, val caller: Offered.Waiting)

    private val waits = mutableListOf<Wait>()

    fun add(runner: SinkRunner, caller: Offered.Waiting) {
        try {
            waits += Wait(runner, caller)
        } catch (_: Throwable) {
            // Nobody would wait for it, nor let a later entry of its thread behind it.
            runner.leaveLine(caller)
        }
    }

    fun isWaitingFor(runner: SinkRunner): Boolean = waits.any { it.runner === runner }

    /** Never throws. */
    fun await() {
        try {
            val start = TimeSource.Monotonic.markNow()
            // The shortest first, so none ends late behind a longer one. Those of one sink keep their order.
            waits.sortBy { it.caller.max }
            waits.forEach { it.runner.awaitRoom(it.caller, start) }
        } catch (_: Throwable) {
            // By index, as an iterator is one more object on what may be a full heap.
            for (index in waits.indices) waits[index].runner.leaveLine(waits[index].caller)
        }
    }
}

/**
 * Whether the calling log call may wait for a sink: not where threads cannot wait, and not inside a sink's call, whose
 * worker the sink waited for may need.
 */
private fun callerMayWait(): Boolean = currentWriter == null && hasThreads
