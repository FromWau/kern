@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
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

    val size: Int
        get() = entries.size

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

/** The [EntryQueue.Node.position] of an entry that was dropped and never queued. */
private const val DROPPED = -1L

/** How long a log call that waits for room sleeps at most before it looks for itself, as its wake can be lost. */
// Worked out at each use, as a full heap can break an initializer for good.
private inline val LONGEST_SLEEP: Duration get() = 1.seconds

/** What became of a log call's offer. */
internal sealed interface Offered {
    /** An enum, so that all of these are loaded by the first log call: one first needed on a full heap stays broken. */
    enum class Outcome : Offered {
        Queued,

        /** Queued, and the worker waits for this one or for as many as there are now, so it must be woken. */
        ForIdleWorker,

        /** An entry was dropped: this one, or one that made room for it. */
        Dropped,

        /** [Dropped] for want of room, the first since [EntryQueue.takeDropped]. */
        DroppedFirst,

        /** This entry was dropped because the queue has ended. */
        DroppedAtEnd,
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

        /** The one in line behind this. Guarded by the queue's lock. */
        @JvmField
        var next: Waiting? = null

        fun endWith(outcome: Outcome) {
            this.outcome = outcome
        }
    }
}

/** What a queue dropped as it was [full], and what because it had ended, all logged between [from] and [to]. */
internal class QueueDrops(
    val full: Long,
    val atEnd: Long,
    val from: Instant,
    val to: Instant,
)

/**
 * What waits for one sink, at most [capacity] entries, in the order they were logged. Past that, [drop] decides which
 * gives way. The worker takes a [Batch] at a time, oldest first, and settles it once it is written or lost.
 *
 * Each level has a line of its own, and each entry its position in the whole, so the oldest entry and the oldest of
 * the least severe are both found by looking at the head of each line.
 */
internal class EntryQueue(
    private val capacity: Int,
    private val drop: DropPolicy,
) {
    // Held for a few steps at a time, with nothing else locked under it and nothing of the user's run. What each entry
    // needs is made before: on native the collector may stop a thread as it makes an object, and every other would wait
    // for that too.
    private val lock = QueueLock()
    private val lines = Array(LogLevel.entries.size) { Line() }
    private var waiting = 0
    private var newestPosition = 0L

    // The batch taken last, until it is settled. A field and no atomic, as it is set in the one step that takes the
    // entries out, in which no call may fail. Only under the lock of whoever drives the queue, and read under this one:
    // every write settles its batch, and the log calls hold this one often enough.
    @Volatile
    private var taken: Batch? = null

    // Whether the entries before the cursors are taken but still linked: unlinking them takes calls, any of which may
    // find the stack full.
    private var isUnlinking = false

    // How many must wait for an offer to wake the worker: one before it first runs and once it found none, a batch
    // while it gathers one, twice as many each time it was asked to wake and has taken none, and zero while it runs.
    private var wakesAt = 1
    private var isEnded = false

    // Log calls waiting for room under DropPolicy.Wait. Room is handed to the first of them as it appears, so while
    // one waits the queue is full, but for what goOn has to do first. Linked by hand, as an ArrayDeque that breaks off
    // in a remove is left with a hole for its first, and nobody behind that gets room again.
    private var firstCaller: Offered.Waiting? = null
    private var lastCaller: Offered.Waiting? = null

    // Where findOldest stands in each line, only while it runs and while isUnlinking.
    private val cursors = arrayOfNulls<Node>(lines.size)
    private var takes = 0L

    // A log call waited its whole time and the worker took nothing, so none waits again until it does.
    private var isStuck = false

    /** For an entry whose log call counts nothing any more, or that is offered by none. */
    private val unread = intArrayOf(OWED_TO_ALL, OWED_TO_NONE)

    private var droppedCount = 0L
    private var droppedAtEnd = 0L

    // Kept, as each read of the constants makes a new one, which a full heap fails.
    private val distantFuture = Instant.DISTANT_FUTURE
    private val distantPast = Instant.DISTANT_PAST
    private var droppedFrom = distantFuture
    private var droppedTo = distantPast

    /**
     * Whether a count of what this dropped, or gave to be counted, may be wrong. Set ahead of each step that counts and
     * taken back after it, so that one which a full heap ends with no `catch` run leaves it set. Never taken back then,
     * as nobody can say what was missed.
     */
    // Read without the lock, and only ever set and taken back under it.
    @Volatile
    var isCountBroken: Boolean = false
        private set

    // Whether takeDropped has something to take, read without the lock since every write asks.
    private val hasDropped = AtomicBoolean(false)

    /** The entries waiting and those taken but not yet settled. */
    val size: Int
        get() = lock.withLock { waiting + (taken?.size ?: 0) }

    /** How many log calls wait for room. */
    val waitingCalls: Int
        get() = lock.withLock {
            var count = 0
            var caller = firstCaller
            while (caller != null) {
                count++
                caller = caller.next
            }
            count
        }

    /** Where the newest entry queued so far stands, for [isSettled]. */
    val newest: Long
        get() = lock.withLock {
            goOn()
            newestPosition
        }

    /** What waits, without the batch taken. */
    val view: QueueView
        get() = lock.withLock {
            goOn()
            QueueView(oldestLine()?.first?.position, newestPosition)
        }

    /** Whether every entry up to the position [target] was written or dropped. */
    fun isSettled(target: Long): Boolean = lock.withLock {
        val oldest = taken?.firstPosition ?: oldestLine()?.first?.position
        oldest == null || oldest > target
    }

    /**
     * Queues [entry], or drops one as [drop] says when the queue is full. Never blocks: under [DropPolicy.Wait] it may
     * return [Offered.Waiting], for [awaitRoom]. An entry [behindOwn], with an earlier one of the same log call in
     * line, always gets in line behind it; any other may get in line only where this thread and the caller's [mayWait]
     * allow it.
     *
     * Where this throws, for want of stack or memory, [at] says whether the entry is queued, in line or counted.
     *
     * @param at the numbers of the log call's [Owed].
     */
    fun offer(
        entry: LogEntry,
        behindOwn: Boolean = false,
        mayWait: Boolean = true,
        at: IntArray = unread,
    ): Offered {
        val node = Node(entry)
        return lock.withLock { place(node, behindOwn, mayWait, at) }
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
                    goOn()
                    caller.outcome?.let { return it }
                    if (!left.isPositive() || !callerMayWait()) {
                        if (!left.isPositive()) {
                            if (takes == caller.takesBefore) isStuck = true
                            endWaitsAheadOf(caller)
                        }
                        return outOfLine(caller)
                    }
                }
                caller.thread.park(if (left < LONGEST_SLEEP) left else LONGEST_SLEEP)
                // An interrupted thread does not park.
                if (takeInterrupt()) isInterrupted = true
            }
        } finally {
            if (isInterrupted) interruptAgain()
        }
    }

    /**
     * Takes [caller], whose log call cannot wait, out of line and queues its entry in place of another, so no later one
     * of its thread passes it. Makes no object, as the heap may be full.
     */
    fun leaveLine(caller: Offered.Waiting): Offered.Outcome = lock.withLock { caller.outcome ?: outOfLine(caller) }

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
        goOn()
        val line = oldestLine()
        val oldest = line?.first
        if (oldest == null) {
            wakesAt = 1
            return null
        }
        wakesAt = 0
        // Whatever may fail for want of stack or memory comes before anything leaves the queue.
        val take = takes + 1
        val batch = single?.filledWith(oldest) ?: Batch(findOldest(minOf(limit, waiting)), oldest.position)
        val left = waiting - batch.size
        val next = oldest.next
        if (single != null) line.first = next else isUnlinking = true
        taken = batch
        waiting = left
        takes = take
        isStuck = false
        if (isUnlinking) unlinkTaken() else line.forget(oldest)
        admitCallers()
        return batch
    }

    /** Says [batch] was written or lost. */
    fun settle(batch: Batch) {
        if (taken === batch) taken = null
    }

    /** The batch taken last, if it is not settled. */
    val unsettledBatch: Batch?
        get() = taken

    /** Takes every waiting entry out and has [count] count them. Where that breaks off, [isCountBroken] says so. */
    fun drain(count: (List<LogEntry>) -> Unit) {
        lock.withLock {
            val entries = findOldest(waiting)
            counting {
                isUnlinking = true
                waiting = 0
                count(entries)
            }
            unlinkTaken()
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
            val _ = dropFirst(line, atEnd = 1)
            dropped++
        }
        while (true) {
            val caller = firstCaller ?: break
            if (!caller.node.isSettled) dropped++
            leave(caller) { dropping(it.entry, atEnd = 1) { it.position = DROPPED } }.also { caller.thread.unpark() }
        }
        dropped
    }

    /**
     * Has [count] count what was dropped since the last call, where there is anything. Where that breaks off,
     * [isCountBroken] says so.
     */
    fun takeDropped(count: (QueueDrops) -> Unit) {
        if (!hasDropped.load()) return
        lock.withLock {
            val none = 0L
            if (droppedCount != none) {
                val dropped = QueueDrops(droppedCount - droppedAtEnd, droppedAtEnd, droppedFrom, droppedTo)
                counting {
                    count(dropped)
                    droppedCount = none
                    droppedAtEnd = none
                    droppedFrom = distantFuture
                    droppedTo = distantPast
                }
            }
            hasDropped.store(false)
        }
    }

    // Everything below runs under lock.

    /** Does what a step that broke off left: to unlink what it took, and to give the calls in line their room. */
    private fun goOn() {
        if (isUnlinking) unlinkTaken()
        admitCallers()
    }

    private fun place(node: Node, behindOwn: Boolean, mayWait: Boolean, at: IntArray): Offered {
        goOn()
        if (isEnded) return dropping(node.entry, atEnd = 1) { settled(at) }
        if (waiting < capacity) return add(node, at)
        val getsInLine = behindOwn || !isStuck && mayWait && callerMayWait()
        if (drop !is DropPolicy.Wait || !getsInLine) return replaceWith(node, at)
        val caller = Offered.Waiting(node, currentParkableThread(), drop.max, takes)
        val last = lastCaller
        if (last == null) firstCaller = caller else last.next = caller
        lastCaller = caller
        settled(at)
        return caller
    }

    /**
     * Ends the wait of whoever got in line before [caller], whose time is over: all may wait equally long, so theirs is
     * over too. One still in line may be of a log call that a full heap ended, which nobody else ends.
     */
    private fun endWaitsAheadOf(caller: Offered.Waiting) {
        while (true) {
            val ahead = firstCaller ?: return
            if (ahead === caller) return
            val _ = leave(ahead) { replaceWith(it, unread) }
            ahead.thread.unpark()
        }
    }

    private fun outOfLine(caller: Offered.Waiting): Offered.Outcome = leave(caller) { replaceWith(it, unread) }

    /**
     * Has [settle] queue or drop what [caller] has in line, and then takes it out. In this order, so that it is in line
     * still where that breaks off. Where only the rest of this did, what it was told and its entry stay as they are.
     */
    private inline fun leave(caller: Offered.Waiting, settle: (Node) -> Offered.Outcome): Offered.Outcome {
        val outcome = caller.outcome
            ?: if (caller.node.isSettled) Offered.Outcome.Queued else settle(caller.node)
        caller.endWith(outcome)
        unlink(caller)
        return outcome
    }

    private fun unlink(caller: Offered.Waiting) {
        var before: Offered.Waiting? = null
        var at = firstCaller
        while (at !== caller) {
            before = at
            at = at?.next ?: return
        }
        val next = caller.next
        val first = if (before == null) next else firstCaller
        val last = if (next == null) before else lastCaller
        // Plain fields from here on, as nobody behind a break in the line would get room.
        if (before != null) before.next = next
        firstCaller = first
        lastCaller = last
        caller.next = null
    }

    // In add, replaceWith and what they call, each call comes before the first change for the new entry or is itself
    // that: any may find the stack full, and the entry is then to be neither queued nor counted here.

    private fun add(node: Node, at: IntArray): Offered.Outcome {
        val line = lines[node.entry.level.severity]
        val before = line.lastOrNull()
        val position = newestPosition + 1
        val count = waiting + 1
        val isWakeDue = wakesAt != 0 && count >= wakesAt
        val outcome = if (isWakeDue) Offered.Outcome.ForIdleWorker else Offered.Outcome.Queued
        // Asked for again once twice as many wait, as a full heap can end the call that was to wake it.
        val wakes = if (isWakeDue) count + count else wakesAt
        // Plain fields from here to the last line, without a setter of their own. A full heap can end this at any call,
        // and at a branch not taken before: it is then either not in the queue, or the log call owes nothing for it.
        if (before == null) line.first = node else before.next = node
        line.last = node
        node.position = position
        newestPosition = position
        waiting = count
        wakesAt = wakes
        settled(at)
        return outcome
    }

    /** Queues [node] in place of the one [drop] gives up, or drops it when that is the one. */
    private fun replaceWith(node: Node, at: IntArray): Offered.Outcome {
        if (isUnlinking) unlinkTaken()
        // For a call in line that got no room as the step that made some broke off.
        if (waiting < capacity) return add(node, at)
        val entry = node.entry
        val gaveWay = when (drop) {
            DropPolicy.Newest -> null
            DropPolicy.Oldest -> oldestLine()
            DropPolicy.LeastSevere, is DropPolicy.Wait ->
                lines.first { it.first != null }.takeIf { it.first!!.entry.level.severity <= entry.level.severity }
        }
        if (gaveWay == null) {
            return dropping(entry, atEnd = 0) {
                node.position = DROPPED
                settled(at)
            }
        }
        val outcome = dropFirst(gaveWay, atEnd = 0)
        val _ = add(node, at)
        return outcome
    }

    /** Drops the oldest entry of [line], and counts [atEnd] as dropped because the queue has ended. */
    private fun dropFirst(line: Line, atEnd: Int): Offered.Outcome {
        val first = line.first!!
        val next = first.next
        val left = waiting - 1
        val outcome = dropping(first.entry, atEnd) {
            line.first = next
            waiting = left
        }
        line.forget(first)
        return outcome
    }

    /**
     * Counts [entry] as dropped once [leave] has taken it out of the queue, by writes of plain fields alone. One for
     * [atEnd] because the queue has ended, which whoever ended it reports, and else zero.
     */
    private inline fun dropping(entry: LogEntry, atEnd: Int, leave: () -> Unit): Offered.Outcome {
        // Without a count [takeDropped] finds nothing.
        hasDropped.store(true)
        val from = minOf(entry.timestamp, droppedFrom)
        val to = maxOf(entry.timestamp, droppedTo)
        val count = droppedCount + 1
        val ended = droppedAtEnd + atEnd
        val outcome = when {
            atEnd > 0 -> Offered.Outcome.DroppedAtEnd
            count == 1L -> Offered.Outcome.DroppedFirst
            else -> Offered.Outcome.Dropped
        }
        counting {
            leave()
            droppedCount = count
            droppedAtEnd = ended
            droppedFrom = from
            droppedTo = to
        }
        return outcome
    }

    /** Runs [change], a step that counts, with [isCountBroken] set until it is over. */
    private inline fun counting(change: () -> Unit) {
        val before = isCountBroken
        isCountBroken = true
        change()
        isCountBroken = before
    }

    private fun admitCallers() {
        while (true) {
            val caller = firstCaller ?: return
            // One whose entry has its place already only has to leave the line, which takes no room.
            if (waiting >= capacity && !caller.node.isSettled) return
            val _ = leave(caller) { add(it, unread) }
            caller.thread.unpark()
        }
    }

    /** The [count] oldest entries, which stay queued until [isUnlinking] is set. */
    private fun findOldest(count: Int): List<LogEntry> {
        if (isUnlinking) unlinkTaken()
        lines.forEachIndexed { index, line -> cursors[index] = line.first }
        return List(count) {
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

    /** Takes the entries out of their lines that [findOldest] found. Goes on from where it broke off before. */
    private fun unlinkTaken() {
        lines.forEachIndexed { index, line -> line.removeUpTo(cursors[index]) }
        isUnlinking = false
        // They would keep what is written since then in memory.
        cursors.fill(null)
    }

    private fun oldestLine(): Line? {
        if (isUnlinking) unlinkTaken()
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
        /** Set as it is queued; [DROPPED] once it was dropped ahead of that. */
        @JvmField
        var position: Long = 0

        @JvmField
        var next: Node? = null

        /** Whether it was queued or dropped. Until then it may be in line for room. */
        val isSettled: Boolean
            get() = position != 0L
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
        @JvmField
        var first: Node? = null

        /** The newest one; stale where none is left and [forget] broke off. */
        @JvmField
        var last: Node? = null

        fun lastOrNull(): Node? = if (first == null) null else last

        fun removeUpTo(node: Node?) {
            while (first !== node) {
                val removed = first!!
                first = removed.next
                forget(removed)
            }
        }

        /** Lets go of [removed], which is no longer the [first]. Nothing but memory depends on it. */
        fun forget(removed: Node) {
            if (first == null) last = null
            // A removed node the garbage collector promoted would otherwise keep every later one alive.
            removed.next = null
        }
    }
}

/** The full queues one log call waits for, all at once: at most the longest [DropPolicy.Wait.max] among them. */
internal class WaitsForRoom {
    private class Wait(val runner: SinkRunner, val caller: Offered.Waiting)

    private val waits = mutableListOf<Wait>()

    fun add(runner: SinkRunner, caller: Offered.Waiting) {
        // Where there is no room, nobody would wait for it, nor let a later entry of its thread behind it.
        orWithoutRoom(call = { waits += Wait(runner, caller) }, failed = { runner.leaveLine(caller) })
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
