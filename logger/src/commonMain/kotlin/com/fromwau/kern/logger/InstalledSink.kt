@file:OptIn(ExperimentalAtomicApi::class, InternalKernApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.text.InternalKernApi
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.minusAssign
import kotlin.concurrent.atomics.plusAssign
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The least time between two entries saying how many a sink dropped. */
private val GAP_INTERVAL: Duration = 1.seconds

/**
 * The most entries a [BatchSink] gets in one call: enough that a backlog costs a file one append per few hundred
 * lines, few enough that a failed append retries or drops a bounded amount.
 */
internal const val MAX_BATCH = 256

/** How many different throws one sink reports from rendering and givenUp; past that they only flood the others. */
private const val MAX_THROW_REPORTS = 64

/** No overflow timestamp recorded. */
private const val NO_TIME = Long.MIN_VALUE

/** One call writing [batch] into a sink, told apart from the next even when a retry writes the same batch. */
private class Write(val batch: List<LogEntry>) {
    val started: TimeMark = TimeSource.Monotonic.markNow()
}

/**
 * Where an [InstalledSink] is in its life, in full: what [InstalledSink.state] shows, which removal it is in and the
 * write it runs. Guarded by the sink's lifeLock, so a reader never sees half of a change.
 */
private sealed interface Life {
    /** The worker may write: [write] is the one running, or null between writes. */
    sealed interface Running : Life {
        val write: Write?

        /** In the logger's config. */
        data class Active(override val write: Write?) : Running

        /**
         * Removed as the [removal]th removal of this handle: a write still failing past [deadline] gives up, and once
         * [intakeEnded] and the queue is empty the worker closes the sink.
         */
        data class Draining(
            val removal: Long,
            val deadline: TimeMark,
            val intakeEnded: Boolean,
            override val write: Write?,
        ) : Running
    }

    /** The worker decided its close ends the removal, so a config adding the sink back takes a new handle. */
    data object ClosingForGood : Life

    /** Removed for good; the sink takes no further entries. */
    sealed interface Done : Life {
        /** Closed by the worker, which failed with [failure], if anything. */
        data class Closed(val failure: SinkError?) : Done

        /** Let go of while one write ran too long. */
        data object Abandoned : Done
    }
}

private fun Life.Running.withWrite(write: Write?): Life.Running = when (this) {
    is Life.Running.Active -> copy(write = write)
    is Life.Running.Draining -> copy(write = write)
}

/** What [InstalledSink.state] shows of [life]: a sink closing for good is still Draining until it is Closed. */
private fun shown(life: Life): SinkState = when (life) {
    is Life.Running.Active -> SinkState.Active
    is Life.Running.Draining, Life.ClosingForGood -> SinkState.Draining
    is Life.Done.Closed -> SinkState.Done.Closed
    Life.Done.Abandoned -> SinkState.Done.Abandoned
}

/** The entry written to stand for [gap]. */
private class GapEntry(val gap: Gap, val entry: LogEntry)

/**
 * A [LogSink] in a [Logger]'s config, as [Logger.sinks] lists it: the settings it has there, its health, and
 * the handle to close it. It lives as long as its sink stays in the config, and until a removed sink has written
 * what it had queued.
 */
public class InstalledSink internal constructor(
    /** The sink as it was configured. */
    public val sink: LogSink,
    private val owner: Logger,
    /** The sink's name, read once when it was configured. */
    public val name: String,
    config: SinkConfig,
    private val onFailure: SinkFailure,
    capacity: Int,
    drop: DropPolicy,
    private val predecessor: Job?,
) {
    private val mutableConfig = MutableStateFlow(config)
    private val mutableHealth = MutableStateFlow(SinkHealth())

    // DROP_LATEST would discard the newest without calling onUndeliveredElement, so a full queue refuses the send
    // instead, and offer counts that as the drop.
    private val queue = Channel<LogEntry>(
        capacity = capacity,
        onBufferOverflow = if (drop == DropPolicy.OLDEST) BufferOverflow.DROP_OLDEST else BufferOverflow.SUSPEND,
        onUndeliveredElement = ::undelivered,
    )

    // Every entry accepted is settled once, written or dropped, so flush waits on these instead of a queue size.
    // progress is bumped only while someone waits, so settling an entry takes no lock otherwise.
    private val accepted = AtomicLong(0)
    private val settled = AtomicLong(0)
    private val waiters = AtomicInt(0)
    private val progress = MutableStateFlow(0L)

    // Guards the gap, which a close dropping entries, the worker and a fold of what overflowed all move, and the
    // throws reported.
    private val lock = reentrantLock()
    private var gap: Gap? = null

    // A gap entry whose write failed, written again as this same object: a sink can know it only by identity, so one
    // that put part of it in already leaves that part out. Entries dropped since go into a later gap entry.
    private var failedGapEntry: GapEntry? = null
    private val throwReports = mutableSetOf<String>()

    // What a full queue dropped, counted without a lock by the log calls and folded into gap and health later.
    private val overflowed = AtomicLong(0)
    private val overflowFrom = AtomicLong(NO_TIME)
    private val overflowTo = AtomicLong(NO_TIME)

    private val batches = sink as? BatchSink

    private val closeRequested = AtomicReference<CloseRequest?>(null)

    // Held around every call into the sink, so close never runs during a write.
    private val callLock = reentrantLock()
    private lateinit var scope: CoroutineScope

    // Signalled as a removed sink starts a write, so its stall watch need not poll.
    private val writeStarts = Channel<Unit>(Channel.CONFLATED)

    /** Completes once this handle makes no further call into [sink], so a new handle for it may start. */
    internal val callsReturned: CompletableJob = Job()

    // A flush or close that starts waiting bumps wakes, which cuts a Retry backoff short.
    private val wakes = AtomicLong(0)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    // Guarded by lock: a close giving up on the queue drops the entry waiting for a retry, and one whose write was
    // running then once it fails, counting each here.
    private var abandoning = 0
    private var abandons = 0L
    private var droppedByClose = 0L
    private var retryWaiting: List<LogEntry>? = null
    private var retryClaimed = false

    // Guards life, every read of it included, and the stall watch. Never held while taking callLock. A state
    // collector resumed in place runs under it, which the state KDoc warns about.
    private val lifeLock = reentrantLock()
    private var life: Life = Life.Running.Active(write = null)
    private var removals = 0L
    private var stallWatch: Job? = null

    // What the sink lost by itself: since the last flush or close, which reports it, and since it was added.
    private val lostSinceReport = AtomicLong(0)
    private val lostSinceAdded = AtomicLong(0)

    // Touched by the worker alone.
    private var droppingUntil: TimeMark? = null
    private var gaveUpOn = -1L

    // Touched only while holding callLock.
    private var lastGapWritten: TimeMark? = null
    private var closedSinceWrite = false
    private var lastClose: EmptyResult<SinkError> = Ok(Unit)

    private val mutableState = MutableStateFlow<SinkState>(SinkState.Active)

    /**
     * Whether the sink is in its logger's config, removed and still writing what it had queued, closed for good, or
     * abandoned because, once removed, one write ran five seconds without returning. To wait until a sink you removed
     * is done:
     *
     * ```kotlin
     * old.state.first { it is SinkState.Done }
     * ```
     *
     * To delete what the sink wrote, wait for Closed alone: an Abandoned sink may still be inside its write.
     *
     * A collector resumed in place, on `Dispatchers.Unconfined` or `Dispatchers.Main.immediate`, runs inside the
     * sink's change of state: it must not block or call this logger there, or the sink waits on it.
     */
    public val state: StateFlow<SinkState> = mutableState.asStateFlow()

    /** The settings the sink has in its logger's config, or had when it was removed. */
    public val config: StateFlow<SinkConfig> = mutableConfig.asStateFlow()

    /**
     * What the sink has dropped and failed on. Quiet while every write succeeds. Entries a full queue drops show here
     * once the sink's worker takes its next entry, a flush or close starts, or you read this property.
     */
    public val health: StateFlow<SinkHealth>
        get() {
            foldOverflow()
            return readOnlyHealth
        }

    private val readOnlyHealth = mutableHealth.asStateFlow()

    /**
     * How many entries are waiting for the sink right now, those it is writing included: up to the sink's capacity
     * plus one, or plus 256 for a `FileSink`, which writes up to that many at once.
     */
    public val queued: Int
        get() = (accepted.load() - settled.load()).toInt()

    /** How many dropped entries the gap entries not yet written will report. */
    internal val pendingGap: Long
        get() {
            foldOverflow()
            return lock.withLock { (gap?.count ?: 0) + (failedGapEntry?.gap?.count ?: 0) }
        }

    /**
     * Waits up to [timeout] for the entries already queued to be written, then closes the sink, releasing what it
     * holds open. A sink waiting out a [SinkFailure.Retry] backoff tries again at once. The sink stays configured
     * and its [state] does not change: the next entry is written as usual, reopening what it needs.
     *
     * A write that fails under [SinkFailure.Retry] while close waits is tried again after the sink's backoff, until
     * it is written or the time runs out. Then the entries still queued are dropped, counted in [SinkHealth.dropped],
     * and the sink is closed anyway, once a write still running returns. Under [SinkFailure.Drop] a failed write
     * loses its entry as usual and close goes on waiting for the rest.
     * Called from inside this sink's own write it cannot wait for itself: it reports [SinkError.TimedOut] at once and
     * leaves the sink open. On JS and Wasm, where a thread cannot wait, entries still queued are dropped the same
     * way; use [Logger.awaitClosed] there.
     *
     * @return `Ok` only when the sink wrote everything queued before the call, never lost an entry since it was
     *   added, and closed cleanly. Otherwise [CloseError] with this sink's errors under its name, as [Logger.close]
     *   reports them: [SinkError.TimedOut] with every entry not yet written, a write still running included, the
     *   error the sink's own close returned or threw, or [SinkError.ClosedAlready] once [state] is [SinkState.Done].
     *   Then [SinkError.Lost] with how many entries it dropped since it was added, those an earlier close dropped
     *   included.
     */
    public fun close(timeout: Duration = 5.seconds): EmptyResult<CloseError> {
        val errors = when {
            currentLife is Life.Done -> closeErrors(SinkError.ClosedAlready)
            currentWriter === this -> closeErrors(SinkError.TimedOut(queued))
            else -> {
                val deadline = TimeSource.Monotonic.markNow() + timeout
                val wait = beginWait()
                val drained = isSettled(wait.target) ||
                    runBlockingOrNull { awaitDrained(wait, timeout, false) == null } == true
                closeAfter(drained, deadline, once = currentLife !is Life.Running.Active)
            }
        }
        return closeResult(listOf(Named(name, errors)))
    }

    override fun toString(): String = "InstalledSink(name=$name, state=${state.value}, queued=$queued)"

    internal fun start(scope: CoroutineScope) {
        this.scope = scope
        val _ = scope.launch(sinkDispatcher()) {
            try {
                // The sink's handle before this one was abandoned in a call that may still be running.
                predecessor?.join()
                closeIfRequested()
                while (true) {
                    if (isAbandoned) {
                        callingSink {
                            giveUpFailedGapEntry()
                            val _ = closeSinkOnce()
                        }
                        break
                    }
                    val entry = queue.tryReceive().getOrNull()
                    if (entry != null) {
                        deliver(batchFrom(entry))
                        closeIfRequested()
                    } else if (isDrainedAndRetired()) {
                        // Added back while that close ran: the next entry reopens what the sink needs.
                        if (closeForGood()) break
                    } else {
                        select {
                            queue.onReceive { deliver(batchFrom(it)) }
                            wake.onReceive {}
                        }
                        closeIfRequested()
                    }
                }
            } finally {
                closeIfRequested()
                // A gap entry still failing is otherwise written with the next batch, which this handle has no more of.
                giveUpFailedGapEntry()
                if (callsReturned.complete() && isAbandoned) owner.pruneDone()
            }
        }
    }

    /**
     * Starts a removed sink's drain deadline. Its worker closes the sink once the returned retirement's intake has
     * ended and it drained, unless [reclaim] takes it back first. One write running for [timeout] abandons it.
     */
    internal fun retire(timeout: Duration): Retirement {
        val retirement = lifeLock.withLock {
            val removal = ++removals
            // Only a configured sink is removed, and a configured sink is Active.
            val running = life as? Life.Running ?: return Retirement(removal)
            val deadline = TimeSource.Monotonic.markNow() + timeout
            moveTo(Life.Running.Draining(removal, deadline, intakeEnded = false, write = running.write))
            stallWatch?.cancel()
            // On a view of its own: one that abandons its sink may wait for a configure, and holds up no other.
            stallWatch = scope.launch(sinkDispatcher()) { watchWrites(timeout, removal) }
            Retirement(removal)
        }
        wakeUp()
        return retirement
    }

    /**
     * Takes a removed sink back into a config, keeping its queue, order and health; false once its worker has closed
     * it for good, and a new handle must take its place.
     */
    internal fun reclaim(): Boolean = lifeLock.withLock {
        val running = life as? Life.Running ?: return false
        moveTo(Life.Running.Active(running.write))
        stallWatch?.cancel()
        stallWatch = null
        true
    }

    /** Pairs the sink with [config], as the logger's config now says. */
    internal fun applyConfig(config: SinkConfig) {
        mutableConfig.value = config
    }

    /** Runs on a close that gives up on the queue right after it wakes the worker, so a test can let the worker run. */
    internal var afterAbandonWake: () -> Unit = {}

    /** Runs on the worker right after it counted a close's drop, so a test can let a close count its drop then. */
    internal var afterCloseDropCounted: () -> Unit = {}

    /** Runs on a close right before it takes the sink to close it, so a test can change the sink's state first. */
    internal var beforeCloseCall: () -> Unit = {}

    /** Runs as a fold takes what a full queue dropped, before health counts it, so a test can read health then. */
    internal var afterOverflowTaken: () -> Unit = {}

    /** Runs on the worker right after its close of a removed, drained sink, so a test can add the sink back then. */
    internal var afterRetiringClose: () -> Unit = {}

    /** What the close that ended the sink's removal failed with, once it is [SinkState.Done.Closed]. */
    internal val retiredWith: SinkError?
        get() = (currentLife as? Life.Done.Closed)?.failure

    /** Whether the sink was removed for good and its worker has finished or was let go of. */
    internal val isDone: Boolean
        get() = currentLife is Life.Done

    private val isAbandoned: Boolean
        get() = currentLife == Life.Done.Abandoned

    private val currentLife: Life
        get() = lifeLock.withLock { life }

    /** Guarded by [lifeLock]: [state] changes in the same step as [life], so the two never disagree. */
    private fun moveTo(next: Life) {
        life = next
        mutableState.value = shown(next)
    }

    /** Queues [entry] for the worker, or drops one by its [DropPolicy] when the queue is full. Never blocks. */
    internal fun offer(entry: LogEntry) {
        accepted += 1
        if (queue.trySend(entry).isSuccess) return
        overflow(entry)
    }

    /** How many entries the sink lost since the last flush or close, but for those a close reported as pending. */
    internal fun takeLostSinceReport(): Long = lostSinceReport.exchange(0)

    /** How many entries the sink lost since it was added, those a close dropped included. */
    internal val lostInAll: Long
        get() = lostSinceAdded.load() + lock.withLock { droppedByClose }

    /**
     * What a close reports for this sink: [failure], then [SinkError.Lost] with every entry lost since it was added,
     * those dropped by closes up to [closeDrops] included. A flush after this reports only what is lost from now on.
     */
    internal fun closeErrors(
        failure: SinkError?,
        closeDrops: Long = lock.withLock { droppedByClose },
    ): List<SinkError> {
        // Reset before reading: a loss racing this call then reaches the next flush as well, rather than no flush.
        lostSinceReport.store(0)
        val lost = lostSinceAdded.load() + closeDrops
        return listOfNotNull(failure, lost.takeIf { it > 0 }?.let(SinkError::Lost))
    }

    /** Counts entries [sink] lost by itself, such as the lines of a deleted file, in health and the next gap entry. */
    internal fun droppedBySink(lost: Gap) {
        countLost(lost.count)
        lock.withLock { gap = lost.plus(gap) }
        mutableHealth.update { it.copy(dropped = it.dropped + lost.count) }
    }

    /** Reports what [what] threw while this sink rendered an entry, unless this sink reported the same before. */
    internal fun renderingThrew(what: String, thrown: Throwable) {
        reportThrowOnce("render $what", "sink \"$name\" could not render $what", thrown)
    }

    /** Reports [thrown] with its stack trace, unless this sink reported a throw of its class under [key] before. */
    private fun reportThrowOnce(key: String, message: String, thrown: Throwable) {
        val first = lock.withLock { throwReports.size < MAX_THROW_REPORTS && throwReports.add("$key ${thrown::class}") }
        if (first) owner.reportThrow(message, thrown, from = this)
    }

    /** What a flush or close waits for, taken as it starts; it also cuts a Retry backoff short. */
    internal fun beginWait(): Wait {
        foldOverflow()
        val wait = Wait(this, accepted.load(), mutableHealth.value.failures)
        wakeUp()
        return wait
    }

    /**
     * Waits up to [timeout] for everything [wait] covers to be written or dropped; null once it is, or why not. With
     * [retryFailureEndsWait], a write failing under [SinkFailure.Retry] ends the wait with [Pending.GaveUp]. A
     * failure under [SinkFailure.Drop] holds up nothing behind it, so the wait goes on.
     */
    internal suspend fun awaitDrained(wait: Wait, timeout: Duration, retryFailureEndsWait: Boolean): Pending? {
        if (isSettled(wait.target)) return null
        val failureEndsWait = retryFailureEndsWait && onFailure is SinkFailure.Retry
        if (timeout.isPositive()) {
            val _ = whileWaiting {
                withTimeoutOrNull(timeout) {
                    combine(progress, mutableHealth) { _, health ->
                        isSettled(wait.target) || (failureEndsWait && health.failures > wait.failures)
                    }.first { it }
                }
            }
        }
        if (isSettled(wait.target)) return null
        foldOverflow()
        val health = mutableHealth.value
        val failure = health.lastError?.takeIf { failureEndsWait && health.failures > wait.failures }
        return if (failure != null) Pending.GaveUp(queued, failure) else Pending.TimedOut(queued)
    }

    /**
     * Ends a close that has waited: drops what is left unless [drained], then closes the sink before [deadline]; with
     * [once], not again if nothing was written since its last close. Returns what the close reports for the sink.
     */
    internal fun closeAfter(drained: Boolean, deadline: TimeMark, once: Boolean): List<SinkError> = finishClose(
        drained,
        once,
        settleOrGiveUp = { target -> val _ = runBlockingOrNull { awaitSettled(target, deadline) } },
        lockCall = {
            val predecessorReturned = predecessor == null ||
                predecessor.isCompleted ||
                runBlockingOrNull { withTimeoutOrNull(-deadline.elapsedNow()) { predecessor.join() } } != null
            predecessorReturned && (callLock.tryLock() || runBlockingOrNull { awaitCallLock(deadline) } == true)
        },
    )

    /** [closeAfter] without blocking a thread while a write runs. */
    internal suspend fun awaitCloseAfter(
        drained: Boolean,
        deadline: TimeMark,
        once: Boolean,
    ): List<SinkError> = finishClose(
        drained,
        once,
        settleOrGiveUp = { target -> awaitSettled(target, deadline) },
        lockCall = {
            val predecessorReturned = predecessor == null ||
                withTimeoutOrNull(-deadline.elapsedNow()) { predecessor.join() } != null
            predecessorReturned && (callLock.tryLock() || awaitCallLock(deadline))
        },
    )

    private fun isSettled(target: Long): Boolean = settled.load() >= target

    private suspend fun awaitSettled(target: Long, deadline: TimeMark) {
        val _ = whileWaiting { withTimeoutOrNull(-deadline.elapsedNow()) { progress.first { isSettled(target) } } }
    }

    /** Runs [block] counted as a waiter, so every entry settled meanwhile bumps [progress]. */
    private inline fun <T> whileWaiting(block: () -> T): T {
        waiters += 1
        try {
            return block()
        } finally {
            waiters -= 1
        }
    }

    private inline fun finishClose(
        drained: Boolean,
        once: Boolean,
        settleOrGiveUp: (target: Long) -> Unit,
        lockCall: () -> Boolean,
    ): List<SinkError> {
        // What this close drops is reported as its TimedOut; what earlier closes dropped, as lost.
        val earlierCloseDrops = lock.withLock { droppedByClose }
        val pending = if (drained) 0 else abandonQueued(settleOrGiveUp)
        beforeCloseCall()
        val closed = when {
            isAbandoned -> null
            lockCall() -> try {
                closeRequested.store(null)
                when {
                    // Its worker closes an abandoned sink once the write it was let go in returns.
                    isAbandoned -> null
                    // Its worker closed it for good meanwhile, which is the close this one waited to make.
                    isDone -> retiredWith?.let(::Err) ?: Ok(Unit)
                    else -> closeSinkLocked(once)
                }
            } finally {
                callLock.unlock()
            }
            else -> {
                requestClose(once)
                null
            }
        }
        val failure = when {
            pending > 0 -> SinkError.TimedOut(pending)
            isAbandoned -> null
            closed == null -> SinkError.TimedOut(0)
            else -> closed.errorOrNull()
        }
        return closeErrors(failure, earlierCloseDrops)
    }

    /**
     * Drops every entry still queued, and the one the worker is retrying or whose write fails before [settleOrGiveUp]
     * returns. Returns how many entries it dropped, plus any write still running then, which is left to land or be
     * retried.
     */
    private inline fun abandonQueued(settleOrGiveUp: (target: Long) -> Unit): Int {
        val target = accepted.load()
        val before = lock.withLock { droppedByClose }
        // Emptied before the worker is woken or its retry claimed, so it cannot take an entry this close gives up on.
        while (true) {
            val entry = queue.tryReceive().getOrNull() ?: break
            loseAll(listOf(entry), byClose = true)
        }
        lock.withLock {
            abandoning++
            abandons++
            retryWaiting?.takeUnless { retryClaimed }?.let { batch ->
                retryClaimed = true
                loseAll(batch, byClose = true)
            }
        }
        wakeUp()
        afterAbandonWake()
        try {
            if (!isSettled(target)) settleOrGiveUp(target)
        } finally {
            lock.withLock { abandoning-- }
        }
        return lock.withLock { droppedByClose - before + (target - settled.load()).coerceAtLeast(0) }.toInt()
    }

    /**
     * Waits for a retry, unless a close is giving up on the queue or gave up while this write ran: then the entries
     * that just failed are its drop, dropped and settled here.
     */
    private fun beginRetryWait(batch: List<LogEntry>, abandonsBefore: Long): Boolean = lock.withLock {
        if (closeGaveUpSince(abandonsBefore)) {
            loseAll(batch, byClose = true)
            true
        } else {
            retryWaiting = batch
            false
        }
    }

    /** Guarded by [lock]: whether a close is giving up on the queue, or gave up since [abandonsBefore]. */
    private fun closeGaveUpSince(abandonsBefore: Long): Boolean = abandoning > 0 || abandons != abandonsBefore

    /**
     * Ends a retry wait: null when a close claimed the entries meanwhile, and has dropped and settled them; otherwise
     * the close count the retry starts from, taken as the entries leave a close's reach.
     */
    private fun endRetryWait(): Long? = lock.withLock {
        retryWaiting = null
        val claimed = retryClaimed
        retryClaimed = false
        if (claimed) null else abandons
    }

    private fun wakeUp() {
        wakes += 1
        val _ = wake.trySend(Unit)
    }

    /** [first], and for a [BatchSink] whatever else is queued behind it, up to [MAX_BATCH] entries. */
    private fun batchFrom(first: LogEntry): List<LogEntry> {
        if (batches == null) return listOf(first)
        val batch = ArrayList<LogEntry>()
        batch += first
        while (batch.size < MAX_BATCH) batch += queue.tryReceive().getOrNull() ?: break
        return batch
    }

    private suspend fun deliver(batch: List<LogEntry>) {
        foldOverflow()
        var abandonsBefore = lock.withLock { abandons }
        while (true) {
            if (droppingUntil?.hasNotPassedNow() == true) return loseAll(batch)
            if (hasGivenUp()) return loseAll(batch)

            val seen = wakes.load()
            val write = Write(batch)
            if (!beginWrite(write)) return
            val error = attempt(batch)
            if (!endWrite(write)) return giveUpInSink(batch)
            if (error == null) {
                if (mutableHealth.value.failingSince != null) mutableHealth.update { it.copy(failingSince = null) }
                owner.wroteSuccessfully(name)
                return settle(batch.size)
            }

            failed(error)
            when (onFailure) {
                is SinkFailure.Retry -> {
                    if (drainingDeadline()?.hasPassedNow() == true) {
                        giveUp(batch)
                        return giveUpInSink(batch)
                    }
                    if (beginRetryWait(batch, abandonsBefore)) return giveUpInSink(batch)
                    awaitRetry(onFailure.backoff, seen)
                    abandonsBefore = endRetryWait() ?: return giveUpInSink(batch)
                }
                is SinkFailure.Drop -> {
                    droppingUntil = TimeSource.Monotonic.markNow() + onFailure.backoff
                    loseAll(batch, byClose = lock.withLock { closeGaveUpSince(abandonsBefore) })
                    return giveUpInSink(batch)
                }
            }
        }
    }

    /** Waits out [backoff], or less once a flush or close has started waiting since [seen] or the retire deadline. */
    private suspend fun awaitRetry(backoff: Duration, seen: Long) {
        // delay(ZERO) returns without suspending, which would spin past a cancelled worker.
        if (!backoff.isPositive()) return yield()
        val limit = drainingDeadline()?.let { minOf(backoff, -it.elapsedNow()) } ?: backoff
        val _ = withTimeoutOrNull(limit) {
            while (wakes.load() == seen) wake.receive()
        }
    }

    /**
     * Tells a [BatchSink] that [batch], which it failed on, will not be handed to it again. Always after the batch is
     * settled, which a close or the stall watch may do on its own thread without waiting for the worker.
     */
    private fun giveUpInSink(batch: List<LogEntry>) {
        val sink = batches ?: return
        callingSink {
            try {
                sink.givenUp(batch)
            } catch (e: Throwable) {
                // Once per class: givenUp follows every failed batch, so a sink throwing there would flood the report.
                reportThrowOnce("givenUp", "sink \"$name\" threw from givenUp", e)
            }
        }
    }

    /**
     * Gives the gap entry still failing up to the sink, once this handle writes nothing more. Its count is not written
     * again: the sink may have kept part of the entry, and a new handle starts a gap of its own.
     */
    private fun giveUpFailedGapEntry() {
        val failed = takeFailedGapEntry() ?: return
        giveUpInSink(listOf(failed.entry))
    }

    /** A removed sink still failing past its deadline: [batch] and everything queued behind it are dropped. */
    private fun giveUp(batch: List<LogEntry>) {
        gaveUpOn = lifeLock.withLock { (life as? Life.Running.Draining)?.removal ?: -1 }
        loseAll(batch)
    }

    /** The removal's give-up deadline while the sink is Draining, else null. */
    private fun drainingDeadline(): TimeMark? = (currentLife as? Life.Running.Draining)?.deadline

    /** Marks [write] as running, so the stall watch can abandon it; false once the sink was abandoned. */
    private fun beginWrite(write: Write): Boolean {
        val draining = lifeLock.withLock {
            val running = life as? Life.Running ?: return false
            moveTo(running.withWrite(write))
            running is Life.Running.Draining
        }
        if (draining) {
            val _ = writeStarts.trySend(Unit)
        }
        return true
    }

    /** False when the stall watch abandoned [write] while it ran, and has counted its entries as lost. */
    private fun endWrite(write: Write): Boolean = lifeLock.withLock {
        val running = life as? Life.Running
        if (running?.write !== write) return false
        moveTo(running.withWrite(null))
        true
    }

    /** Abandons the [removal]th removal once one write has run for [timeout] without returning. */
    private suspend fun watchWrites(timeout: Duration, removal: Long) {
        while (true) {
            val draining = currentLife as? Life.Running.Draining
            if (draining?.removal != removal) return
            val write = draining.write
            if (write == null) {
                writeStarts.receive()
                continue
            }
            val left = timeout - write.started.elapsedNow()
            if (left.isPositive()) delay(left) else if (abandonIfRunning(write, removal)) return
        }
    }

    /**
     * Lets go of a removed sink whose [write] is still running: the entries in it and those still queued are lost,
     * and the sink is [SinkState.Done.Abandoned]. False when [write] has returned meanwhile.
     */
    private fun abandonIfRunning(write: Write, removal: Long): Boolean {
        val abandoned = lifeLock.withLock {
            val draining = life as? Life.Running.Draining
            if (draining?.removal != removal) return true
            if (draining.write !== write) return false
            loseAll(write.batch)
            // Each entry still queued reaches undelivered, which counts it lost; a later offer is refused and counted.
            queue.cancel()
            moveTo(Life.Done.Abandoned)
            stallWatch = null
            true
        }
        if (abandoned) owner.pruneDone()
        return true
    }

    private fun hasGivenUp(): Boolean =
        gaveUpOn >= 0 && (currentLife as? Life.Running.Draining)?.removal == gaveUpOn

    private fun isDrainedAndRetired(): Boolean = lifeLock.withLock { isDrainedAndRetiredLocked() }

    private fun isDrainedAndRetiredLocked(): Boolean =
        (life as? Life.Running.Draining)?.intakeEnded == true && queued == 0

    /**
     * Closes a removed sink that drained and, unless it was added back meanwhile, ends its removal: false then. The
     * last call into the sink and the move to Closed happen under one hold of [callLock], so a close waiting for it
     * finds the sink Closed and never calls it again.
     */
    private fun closeForGood(): Boolean {
        val finished = callingSink {
            val closed = closeSinkLocked(once = true)
            val finished = lifeLock.withLock {
                isDrainedAndRetiredLocked().also { if (it) moveTo(Life.ClosingForGood) }
            }
            if (finished) {
                giveUpFailedGapEntry()
                lifeLock.withLock {
                    moveTo(Life.Done.Closed(closed.errorOrNull()))
                    stallWatch?.cancel()
                    stallWatch = null
                }
            }
            finished
        }
        afterRetiringClose()
        if (finished) owner.pruneDone()
        return finished
    }

    /**
     * Writes the gap entry that failed before, or else the gap left by dropped entries if one is due, then [batch]: a
     * [BatchSink] in one call with the gap first, any other sink one entry at a time. Returns why that failed, or null.
     */
    private fun attempt(batch: List<LogEntry>): SinkError? = callingSink {
        val gapEntry = takeFailedGapEntry()
            ?: if (lastGapWritten?.let { it.elapsedNow() >= GAP_INTERVAL } != false) takeGapEntry() else null
        val gapError: SinkError?
        val error: SinkError?
        if (batches != null) {
            error = writeBatch(batches, if (gapEntry == null) batch else listOf(gapEntry.entry) + batch)
            gapError = error
        } else {
            gapError = gapEntry?.let { writeOne(it.entry) }
            error = gapError ?: writeOne(batch.single())
        }
        if (gapEntry != null) gapWritten(gapEntry, gapError)
        error
    }

    /** Runs [block] holding [callLock], with this sink as the thread's current writer. */
    private inline fun <T> callingSink(block: () -> T): T {
        val previous = currentWriter
        callLock.lock()
        currentWriter = this
        try {
            return block()
        } finally {
            currentWriter = previous
            callLock.unlock()
        }
    }

    private fun writeOne(entry: LogEntry): SinkError? = try {
        closedSinceWrite = false
        sink.write(entry, mutableConfig.value).errorOrNull()
    } catch (e: Throwable) {
        // A CancellationException included: write does not suspend, so it is the sink's own.
        threw(e)
    }

    private fun writeBatch(sink: BatchSink, entries: List<LogEntry>): SinkError? = try {
        closedSinceWrite = false
        sink.writeBatch(entries, mutableConfig.value).errorOrNull()
    } catch (e: Throwable) {
        threw(e)
    }

    /** Reports the throw with its stack trace; [failed] then finds the name reported and adds no second line. */
    private fun threw(thrown: Throwable): SinkError {
        owner.reportFirstFailure(this, "sink \"$name\" threw", thrown)
        return SinkError.Dropped(Thrown(thrown))
    }

    // Called by the channel for the oldest entry a full queue drops.
    private fun undelivered(entry: LogEntry) {
        overflow(entry)
    }

    /** Counts [entry], dropped by a full queue, with no lock: the next gap entry and health pick it up. */
    private fun overflow(entry: LogEntry) {
        val at = entry.timestamp.toEpochNanos()
        val _ = overflowFrom.compareAndSet(NO_TIME, at)
        overflowTo.store(at)
        overflowed += 1
        countLost(1)
        settle(1)
    }

    /** Moves what a full queue dropped into the pending gap and [SinkHealth.dropped]. */
    private fun foldOverflow() {
        // Whole under the lock: a reader finding the count already taken waits until health shows it.
        lock.withLock {
            val count = overflowed.exchange(0)
            if (count == 0L) return
            afterOverflowTaken()
            // A drop racing this fold may lend its time to one fold and its count to the next.
            val from = overflowFrom.exchange(NO_TIME)
            val to = overflowTo.exchange(NO_TIME)
            val first = from.takeIf { it != NO_TIME } ?: to
            val last = to.takeIf { it != NO_TIME } ?: from
            val span = if (first == NO_TIME) {
                Clock.System.now().let { Gap(count, it, it) }
            } else {
                Gap(count, minOf(first, last).toInstant(), maxOf(first, last).toInstant())
            }
            gap = span.plus(gap)
            mutableHealth.update { it.copy(dropped = it.dropped + count) }
        }
    }

    /** Takes the pending gap, what a full queue dropped included, leaving none. */
    private fun takeGap(): Gap? {
        foldOverflow()
        return lock.withLock { gap.also { gap = null } }
    }

    private fun failed(error: SinkError) {
        mutableHealth.update {
            it.copy(
                failures = it.failures + 1,
                failingSince = it.failingSince ?: Clock.System.now(),
                lastError = error,
            )
        }
        owner.reportFirstFailure(this, "sink \"$name\" failed: $error", thrown = null)
    }

    /**
     * Counts [batch] as dropped and settled; [byClose] when a close gave up on it, which reports it as pending, and
     * every later close as lost.
     */
    private fun loseAll(batch: List<LogEntry>, byClose: Boolean = false) {
        if (!byClose) countLost(batch.size.toLong())
        mutableHealth.update { it.copy(dropped = it.dropped + batch.size) }
        // Settled in the step that counts it, so a close reading both never counts a drop as dropped and as pending.
        lock.withLock {
            if (byClose) droppedByClose += batch.size
            batch.forEach { gap = gap.plus(it) }
            settle(batch.size)
        }
        if (byClose) afterCloseDropCounted()
    }

    private fun countLost(count: Long) {
        lostSinceReport += count
        lostSinceAdded += count
    }

    private fun settle(count: Int) {
        settled += count.toLong()
        if (waiters.load() > 0) progress.value = settled.load()
    }

    private fun closeIfRequested() {
        if (closeRequested.load() == null) return
        callLock.withLock { closeIfRequestedLocked() }
    }

    private fun closeIfRequestedLocked() {
        val request = closeRequested.exchange(null) ?: return
        // A Closed sink's worker closed it last, after anything a request could still be waiting for.
        if (!isDone) {
            val _ = closeSinkLocked(once = request == CloseRequest.Once)
        }
    }

    /**
     * Leaves the close to whoever next holds [callLock] after a write: the worker, or this call if it is free now.
     * With [once], as [closeSinkLocked] takes it, unless a close without it is already asked for.
     */
    private fun requestClose(once: Boolean) {
        if (once) {
            val _ = closeRequested.compareAndSet(null, CloseRequest.Once)
        } else {
            closeRequested.store(CloseRequest.Always)
        }
        // Inside this sink's own write the reentrant lock would let us in mid-write; the worker closes after it.
        if (currentWriter === this) return
        // The worker may have finished its write and checked for a request before the store above.
        if (predecessor?.isCompleted != false && callLock.tryLock()) {
            try {
                closeIfRequestedLocked()
            } finally {
                callLock.unlock()
            }
        }
    }

    // atomicfu's lock has no timed tryLock; this runs on the calling thread, which then owns the lock.
    private suspend fun awaitCallLock(deadline: TimeMark): Boolean {
        while (!callLock.tryLock()) {
            if (deadline.hasPassedNow() || isAbandoned) return false
            delay(1.milliseconds)
        }
        return true
    }

    /**
     * Writes a pending gap, then closes the sink; with [once], only if something was written since its last close.
     * Entries the close itself lost get their gap written after it, and the sink is closed again. A failed close,
     * or a gap it could not write, is a failure of the sink like a failed write.
     */
    private fun closeSinkLocked(once: Boolean = false): EmptyResult<SinkError> {
        if (once && closedSinceWrite) return lastClose
        val closed = callingSink {
            val gapFailure = writeGapLocked()
            val closeFailure = closeSinkOnce()
            foldOverflow()
            val lostWhileClosing = gapFailure == null && lock.withLock { gap != null }
            val lateGapFailure = if (lostWhileClosing) writeGapLocked() else null
            val recloseFailure = if (lostWhileClosing && lateGapFailure == null) closeSinkOnce() else null
            val failure = closeFailure ?: recloseFailure ?: gapFailure ?: lateGapFailure
            if (failure == null) Ok(Unit) else Err(failure)
        }
        closed.errorOrNull()?.let(::failed)
        closedSinceWrite = true
        lastClose = closed
        return closed
    }

    private fun closeSinkOnce(): SinkError? = try {
        sink.close().errorOrNull()
    } catch (e: Throwable) {
        threw(e)
    }

    /** Writes the gap entry that failed before, then the pending gap, if any; returns why that failed, or null. */
    private fun writeGapLocked(): SinkError? {
        takeFailedGapEntry()?.let { failed ->
            val error = writeOne(failed.entry)
            gapWritten(failed, error)
            if (error != null) return error
        }
        val pending = takeGapEntry() ?: return null
        return writeOne(pending.entry).also { gapWritten(pending, it) }
    }

    private fun takeFailedGapEntry(): GapEntry? = lock.withLock { failedGapEntry.also { failedGapEntry = null } }

    /** An entry for the pending gap, which is then no longer pending; null when nothing was dropped. */
    private fun takeGapEntry(): GapEntry? = takeGap()?.let { GapEntry(it, gapEntry(it)) }

    /** Notes that [written] went in, or with an [error] keeps it to be written again. */
    private fun gapWritten(written: GapEntry, error: SinkError?) {
        if (error == null) {
            lastGapWritten = TimeSource.Monotonic.markNow()
        } else {
            lock.withLock { failedGapEntry = written }
        }
    }

    /** A close left to the next holder of [callLock]: [Once] skips it when nothing was written since the last. */
    private enum class CloseRequest { Once, Always }

    /** What a flush or close waits for on one sink: [target] settled, unless a write fails past [failures]. */
    internal class Wait(val sink: InstalledSink, val target: Long, val failures: Long)

    /** One removal of this sink from a config, whose intake ends once the last log call sending to it has. */
    internal inner class Retirement(private val removal: Long) {
        /** Takes no further entries, unless the sink was added back or removed again since. */
        fun endIntake() {
            val ended = lifeLock.withLock {
                val draining = life as? Life.Running.Draining
                if (draining?.removal == removal) {
                    moveTo(draining.copy(intakeEnded = true))
                    true
                } else {
                    false
                }
            }
            if (ended) wakeUp()
        }
    }
}

private const val NANOS_PER_SECOND = 1_000_000_000L

// Fits a Long until the year 2262.
private fun Instant.toEpochNanos(): Long = epochSeconds * NANOS_PER_SECOND + nanosecondsOfSecond

private fun Long.toInstant(): Instant =
    Instant.fromEpochSeconds(floorDiv(NANOS_PER_SECOND), mod(NANOS_PER_SECOND))
