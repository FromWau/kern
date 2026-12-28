@file:OptIn(ExperimentalAtomicApi::class, InternalKernApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.text.InternalKernApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.minusAssign
import kotlin.concurrent.atomics.plusAssign
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmField
import kotlin.random.Random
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

/**
 * How long a close still waits for a sink's own close once its time has run out, so an idle sink is closed cleanly
 * even by a close that waits for nothing.
 */
internal val CLOSE_GRACE: Duration = 250.milliseconds

/**
 * How many different throws one sink reports from each [ThrowSource], and one [FieldsBlock] from its runs; past that
 * they only flood the others.
 */
internal const val MAX_THROW_REPORTS = 64

/** What of a sink threw, each with reports of its own, so that no other's many throws keep one unsaid. */
internal enum class ThrowSource { WORKER, RENDERING, TRANSFORM, TRANSFORMED_FIELDS, GIVEN_UP }

private val SIGNAL_PAUSE: Duration = 1.milliseconds

/**
 * How much longer than its own timeout a call of a removed [SuspendingSink] may run: its cancelling must come first, on
 * a slow machine too.
 */
private val CANCEL_GRACE: Duration = 1.seconds

/**
 * A [LogSink] in a [Logger]'s config, as [Logger.sinks] lists it: the settings it has there, its health, and
 * the handle to close it. It lives as long as its sink stays in the config, and until a removed sink has written
 * what it had queued.
 */
public class InstalledSink internal constructor(
    configured: ConfiguredSink,
    internal val owner: Logger,
    /** The sink's name, read once when it was configured. */
    public val name: String,
    private val onFailure: SinkFailure,
    private val capacity: Int,
    drop: DropPolicy,
    private val predecessor: Job?,
    private val scope: CoroutineScope,
) {
    /** The sink as it was configured. */
    public val sink: LogSink = configured.sink

    private val publishedConfig = Published(configured.config, scope)

    private val transform = AtomicReference(configured.transform)
    private val publishedHealth = Published(SinkHealth(), scope)

    // Which lock guards what. Where both are held, lifeLock is taken first.
    // - lifeLock: life, every read of it included, with publishedState, removals, openLists, callStarts and stallWatch.
    // - lock: gap and failedGapEntry, throwReports, closeRequest, runningClose and finalOutcome, what closes gave up on
    //   and dropped (abandons to takenFromRetry), and foldedWithoutRoom.
    // The worker looks at closeRequest, retryWaiting and takenFromRetry without it too, and again under it before it
    // acts on what it saw. The queue and the worker have locks of their own.
    private val lifeLock = Lock()
    private val lock = Lock()

    // Every entry it accepts is settled once, written or dropped, so flush waits on that instead of a queue size.
    // progress is bumped only while someone waits, so settling an entry costs little otherwise.
    private val queue = EntryQueue(capacity, drop, onDropped = {
        owner.failAt?.invoke(Logger.Step.COUNTING)
        countLost(1)
    })
    private val waiters = AtomicInt(0)
    private val progress = MutableStateFlow(0L)

    // Whether a signalProgressLater is yet to look.
    private val isSignalling = AtomicBoolean(false)

    // Moved by a close that drops entries, by the worker and by a fold of what overflowed.
    private var gap: Gap? = null

    // A gap entry whose write failed, written again as this same object: a sink can know it only by identity, so one
    // that put part of it in already leaves that part out. Entries dropped since go into a later gap entry.
    private var failedGapEntry: GapEntry? = null
    // The gap entry in the call under way and whether nothing else is in it, for a sink that gives it to Node.js, and
    // what Node.js took of all entries so far.
    private var gapBeingWritten: GapEntry? = null
    private var isGapAlone = false
    private val nodeLines = mutableMapOf<Stream, NodeLines>()
    private val throwReports = mutableMapOf<ThrowSource, MutableSet<String>>()

    private val batches = sink as? BatchSink
    private val suspending = sink as? SuspendingSink
    private val writeStep = if (suspending == null) SinkCall.Step.WRITE else SinkCall.Step.SEND

    // The newest entry a flush or close waits for: up to it a suspending sink sends without gathering more.
    private val urgentUpTo = AtomicLong(0)

    // The close the worker has not made yet, and what it answers once it calls the sink no more.
    private val closeRequest = AtomicReference<CloseRequest?>(null)
    private var runningClose: CloseRequest? = null
    private var finalOutcome: CloseOutcome? = null

    // How many writes have begun, each numbered so, and the newest that failed. A flush gives up on none that began
    // before it: what made that one fail may be over.
    private val writesBegun = AtomicLong(0)

    private val newestFailedWrite = AtomicLong(0)

    // How many writes the sink has answered, by taking or by rejecting entries, and how many entries its transform is
    // done with: tells a slow sink from a stuck one.
    private val stepsTaken = AtomicLong(0)

    // Signalled as a removed sink starts a call, so its stall watch need not poll. A new one for each watch, as the one
    // before may still be leaving its own.
    private val callStarts = AtomicReference(Mailbox<Unit>())

    /** Completes once this handle makes no further call into [sink], so a new handle for it may start. */
    internal val callsReturned: CompletableJob = Job()

    // A flush, a close or the sink's removal bumps wakes, which cuts a Retry backoff short. A mend does not.
    private val wakes = AtomicLong(0)

    // The send under way with all the sink started for it, so a worker that takes over from one stopped in it ends it.
    private val sending = AtomicReference<Job?>(null)

    // A failure of the worker that could not be reported either, for when it next has nothing to do.
    private val unreportedFailure = AtomicReference<Throwable?>(null)

    // The last start of a worker that failed, until one runs. Guarded by lock.
    private var failedStart: FailedStart? = null

    /** What health says of a worker that could not start, and the health to go back to once one runs. */
    private class FailedStart(val error: SinkError, val before: SinkHealth)

    private val work = Work()

    /** The coroutine that calls the sink. A field, as a full stack may fail a call to a getter. */
    @JvmField
    internal val worker: SinkWorker = SinkWorker(owner, scope, work)

    private val taskFailures = scope.coroutineContext[CoroutineExceptionHandler] as? TaskFailures

    // A close giving up on the queue drops the entry waiting for a retry, and one whose write was running then once it
    // fails, counting each here. What it took from its retry the worker still tells the sink of.
    private var abandons = 0L
    private var droppedByClose = 0L

    // The newest of abandons whose close returned its result, in which a write running then was reported as pending.
    private var reportedAbandons = 0L
    private var retryWaiting: Batch? = null

    /** How often in a row the sink failed under [SinkFailure.Retry], from which its pause grows. */
    private val failedInARow = AtomicInt(0)
    private val takenFromRetry = mutableListOf<Batch>()

    private var life: Life = Life.Running.Active(call = null)
    private var removals = 0L

    // The lists holding this sink that a log call may still send through, the one in force included.
    private val openLists = mutableSetOf<Any>()
    private var stallWatch: Job? = null

    // What the sink lost by itself: since the last flush or close, which reports it, and since it was added.
    private val lostSinceReport = AtomicLong(0)
    private val lostSinceAdded = AtomicLong(0)

    // Touched by the worker alone, or by writeHere where that is on the same thread.
    private var droppingUntil: TimeMark? = null
    private var gaveUpOn = -1L
    private var calledFrom: Set<InstalledSink> = emptySet()
    // When the last gap entry was written or rejected. One that failed otherwise goes first in the next write.
    private var lastGapSettled: TimeMark? = null

    // Whether the sink ever rejected a call. From then on a gap entry goes in a call of its own: the sink may reject
    // that one too, which must not cost the app's entries.
    private var hasRejected = false

    // When the last close's time is over, null once something was sent after it: from then on no warning is sent on its
    // own, which could keep a program on Node running for another call that hangs.
    private var warnUntil: TimeMark? = null

    // When the gathering under way ends, for whichever worker goes on with it.
    private var gatherEnd: TimeMark? = null
    private var closedSinceWrite = false
    private var lastClose: EmptyResult<SinkError> = Ok(Unit)

    private val publishedState = Published<SinkState>(SinkState.Active, scope)

    /**
     * Whether the sink is in its logger's config, removed and still writing what it had queued, closed for good, or
     * abandoned because, once removed, one call into it ran for five seconds or more. To wait until a sink you removed
     * is done:
     *
     * ```kotlin
     * old.state.first { it is SinkState.Done }
     * ```
     *
     * To delete what the sink wrote, wait for Closed alone: an Abandoned sink may still be inside its call.
     *
     * [StateFlow.value] is the newest at once, and a collector gets it a moment later, on a thread of the logger's if
     * it is resumed in place, as on `Dispatchers.Unconfined`. It may block and call this logger: no sink, log call,
     * flush or close waits for it, only the other collectors of the same flow may.
     */
    public val state: StateFlow<SinkState> = publishedState

    /** The settings the sink has in its logger's config, or had when it was removed. */
    public val config: StateFlow<SinkConfig> = publishedConfig

    /**
     * What the sink has dropped and failed on. Quiet while every write succeeds. Entries a full queue drops show here
     * once the sink's worker takes its next entry, a flush or close starts, or you read this property.
     */
    public val health: StateFlow<SinkHealth>
        get() {
            foldForCaller()
            return publishedHealth
        }

    /**
     * How many entries are waiting for the sink right now, those it is writing included: up to the sink's capacity
     * plus one, or plus what it is given at once: 256 for a `FileSink`, its own `batch` for a [SuspendingSink].
     */
    public val queued: Int
        get() = queue.size

    /**
     * How long the call into the sink that is running now has taken, a write, a send, its [ConfiguredSink.transform] or
     * its close; null while none runs, as in the backoff before a retry. A sink that hangs fails no write, so this is
     * where it shows: a value that goes on growing. Read it as often as you like, as no log call pays for it.
     *
     * For a sink added back while a call from before its removal still runs, this is how long it has waited for that
     * one. Null once [state] is [SinkState.Done], though the call of an abandoned sink may still hang.
     */
    public val busyFor: Duration?
        get() = lifeLock.withLock { (life as? Life.Running)?.call?.started?.elapsedNow() }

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
     *
     * The sink is closed on its own worker, so this returns by its timeout, or at most a second after it, whatever the
     * sink does in its write or close. On an interrupted thread it waits as usual, and the thread keeps its interrupt.
     *
     * Called from inside this sink's own write it cannot wait for itself: it reports [SinkError.TimedOut] at once and
     * leaves the sink open. On JS and Wasm, where a thread cannot wait, it writes the queued entries itself, as
     * [Logger.close] does there.
     *
     * With no time, such as `close(Duration.ZERO)`, it drops what is queued before it returns and starts no write of
     * it. Only a write already under way goes on, and the warning that says how many were dropped may still be
     * written. On JS and Wasm it still starts one send of a [SuspendingSink].
     *
     * When the stack is nearly full, it changes nothing, as [Logger.close] does then.
     *
     * On Node.js on Linux and macOS, Node may still hold console lines of this sink for a pipe when this returns, and a
     * call to `process.exit()` then loses them. This cannot wait for that and counts them as written: end with
     * [Logger.awaitClosed], or let `main` return instead.
     *
     * @param idle how long to wait while the sink takes nothing, as in [Logger.close].
     * @return `Ok` only when the sink wrote everything queued before the call, never lost an entry since it was
     *   added, and closed cleanly. Otherwise [CloseError] with this sink's errors under its name, as [Logger.close]
     *   reports them: [SinkError.TimedOut] with every entry not yet written, a write still running included, the
     *   error the sink's own close returned or threw, or [SinkError.ClosedAlready] once [state] is [SinkState.Done].
     *   Then [SinkError.Lost] with how many entries it dropped since it was added, those an earlier close dropped
     *   included.
     */
    public fun close(timeout: Duration = 5.seconds, idle: Duration = timeout): EmptyResult<CloseError> {
        if (!hasRoomToWait()) {
            val error = if (isDone) SinkError.ClosedAlready else SinkError.TimedOut(queued)
            return closeResult(listOf(Named(name, listOf(error))))
        }
        if (isDone) return owner.closeResultOf(listOf(CloseEnd(this, SinkError.ClosedAlready)))
        val closing = Closing(
            listOf(this),
            callingHere = sinksCallingHere(),
            WaitLimit(timeout, idle),
            once = { currentLife !is Life.Running.Active },
            isBlocking = true,
        )
        return owner.closeResultOf(closing.block())
    }

    override fun toString(): String = "InstalledSink(name=$name, state=${state.value}, queued=$queued)"

    /**
     * Has the worker, or a new one if it sleeps, try at once what waits for a retry. Never throws, as a caller has more
     * to do than this: where it fails, the worker is mended by the next call.
     */
    private fun hurry() {
        wakes += 1
        mendWorker()
    }

    /** [hurry] without cutting short a backoff that began after the call that asked for it. */
    private fun mendWorker() {
        try {
            worker.mend()
        } catch (_: Throwable) {
            // Left due.
        }
    }

    /** What the worker does for this sink. */
    private inner class Work : SinkWork {
        /**
         * Waits until the sink's handle before this one, abandoned in a call that may still be running, makes no more.
         * False when this one was abandoned meanwhile, with nothing to close as it never called the sink.
         */
        override suspend fun begin(bed: Mailbox<Unit>): Boolean {
            if (predecessor == null || predecessor.isCompleted) return true
            val call = SinkCall(batch = null, SinkCall.Step.WAIT, owner.callClock.load())
            val _ = beginCall(call)
            predecessor.join()
            worker.requirePlace(bed)
            // False too where a close on JS or Wasm called the sink meanwhile, so it does not say whether it was
            // abandoned.
            val _ = endCall(call)
            return !isAbandoned
        }

        override suspend fun doRound(bed: Mailbox<Unit>): Boolean {
            // Both first, as the worker that waited for the retry may have been replaced.
            lock.withLock { retryWaiting }?.let { awaitRetry(it, bed) }
            giveUpTakenFromRetry()
            closeAsAsked()
            if (isAbandoned) {
                closeAbandoned()
                return true
            }
            val batch = if (suspending == null || gather(suspending, bed)) nextBatch() else null
            if (batch != null) {
                owner.failAt?.invoke(Logger.Step.TAKEN)
                owner.stopWorkerAt?.invoke(Logger.Step.TAKEN)
                deliver(batch, bed)
            } else if (isDrainedAndRetired()) {
                val gapFailure = if (suspending == null) null else sendGap(suspending)
                // Added back while that close ran: the next entry reopens what the sink needs.
                if (closeForGood(gapFailure)) return true
            } else {
                unreportedFailure.load()?.let { reportFailure(it, lost = 0) }
                // Such as what a send started and did not wait for.
                taskFailures?.reportKept(scope)
                worker.sleep(bed) { bed.take() }
            }
            return false
        }

        override fun recover(thrown: Throwable): Int {
            owner.failAt?.invoke(Logger.Step.RECOVERING)
            lock.withLock { runningClose }?.let { endBrokenClose(it, thrown) }
            // What the send started would otherwise go on beside the next one.
            sending.load()?.cancel()
            sending.store(null)
            val _ = lifeLock.withLock { (life as? Life.Running)?.let { moveTo(it.withCall(null)) } }
            return lock.withLock {
                retryWaiting = null
                settleOrLose(DropCause.OTHER)
            }
        }

        override fun startFailed(thrown: Throwable, bed: Mailbox<Unit>) {
            try {
                val error = SinkError.Dropped(Thrown(thrown))
                lock.withLock {
                    // Another call may have put a worker in its place meanwhile, which runs or says so itself.
                    if (!worker.hasPlace(bed)) return
                    val current = publishedHealth.value
                    val before = failedStart?.takeIf { it.error === current.lastError }?.before ?: current
                    failedStart = FailedStart(error, before)
                    publishedHealth.update { it.copy(failingSince = it.failingSince ?: now(), lastError = error) }
                }
            } catch (_: Throwable) {
                // The mend that is due starts one all the same.
            }
        }

        override fun started() {
            lock.withLock {
                val failed = failedStart ?: return
                failedStart = null
                // A failure of the sink itself since then stays, as on JS and Wasm, where a flush writes on its own.
                publishedHealth.update { health ->
                    if (health.lastError !== failed.error) return@update health
                    // Null where a write that got through meanwhile ended the streak.
                    val since = health.failingSince?.let { failed.before.failingSince }
                    health.copy(failingSince = since, lastError = failed.before.lastError)
                }
            }
        }

        override fun reportFailure(thrown: Throwable, lost: Int) {
            unreportedFailure.store(null)
            try {
                owner.failAt?.invoke(Logger.Step.REPORTING)
                val loss = if (lost == 0) "" else ", which lost ${entries(lost.toLong())}"
                reportThrowOnce(ThrowSource.WORKER, "sink \"$name\" goes on after its worker failed$loss", thrown)
            } catch (_: Throwable) {
                unreportedFailure.store(thrown)
            }
        }

        override fun end() {
            // A gap entry still failing is otherwise written with the next batch, which this handle has no more of.
            giveUpFailedGapEntry()
            endCloseRequests(CloseOutcome.Abandoned)
            if (callsReturned.complete() && isAbandoned) owner.pruneDone()
        }
    }

    /** Closes the sink after the call it was let go of in has returned, unless that call was its close. */
    private fun closeAbandoned() = callingSink {
        giveUpTakenFromRetry()
        giveUpFailedGapEntry()
        if (!closedSinceWrite) {
            val _ = closeSinkOnce()
        }
    }

    /**
     * Starts a removed sink's drain deadline. Its worker closes the sink once every list holding it has ended and it
     * drained, unless [reclaim] takes it back first. One call running for [timeout] abandons it, or for longer where
     * the sink's own timeout for a call is.
     */
    internal fun retire(timeout: Duration) {
        try {
            goOnRetiring(timeout)
        } finally {
            hurry()
        }
    }

    /** Does what [retire] did not get to if it failed, for a sink that is removed. */
    internal fun goOnRetiring(timeout: Duration) {
        lifeLock.withLock {
            val running = life as? Life.Running ?: return
            val draining = running as? Life.Running.Draining
                ?: Life.Running.Draining(++removals, TimeSource.Monotonic.markNow() + timeout, running.call)
                    .also { moveTo(it) }
            // A full heap can end one before its own code runs.
            if (stallWatch?.isActive == true) return
            // On a view of its own: one that abandons its sink may wait for a configure, and holds up no other.
            val callLimit = if (suspending == null) timeout else maxOf(timeout, suspending.timeout + CANCEL_GRACE)
            val starts = Mailbox<Unit>()
            callStarts.store(starts)
            stallWatch = scope.launchWithRoom(owner.workerDispatcher()) { watchCalls(callLimit, draining.removal, starts) }
        }
    }

    /** Says [list], which log calls send through, holds this sink from now on, until [listEnded]. */
    internal fun listOpened(list: Any) {
        lifeLock.withLock { val _ = openLists.add(list) }
    }

    /** Says no log call sends through [list] any more. Saying so again changes nothing. */
    internal fun listEnded(list: Any) {
        val isLast = lifeLock.withLock {
            val _ = openLists.remove(list)
            openLists.isEmpty()
        }
        if (isLast) wakeUp()
    }

    /**
     * Takes a removed sink back into a config, keeping its queue, order and health; false once its worker has closed
     * it for good, and a new handle must take its place.
     */
    internal fun reclaim(): Boolean = lifeLock.withLock {
        val running = life as? Life.Running ?: return false
        moveTo(Life.Running.Active(running.call))
        stallWatch?.cancel()
        stallWatch = null
        true
    }

    /** Pairs the sink with the settings and transform of [configured], as the logger's config now says. */
    internal fun applyConfig(configured: ConfiguredSink) {
        transform.store(configured.transform)
        publishedConfig.value = configured.config
    }

    /** Runs on a close that gives up on the queue right after it wakes the worker, so a test can let the worker run. */
    internal var afterAbandonWake: () -> Unit = {}

    /** Runs on the worker right after it counted a close's drop, so a test can let a close count its drop then. */
    internal var afterCloseDropCounted: () -> Unit = {}

    /** Runs as a flush or close begins to wait on a thread of the logger's, so a test can hold it there. */
    internal var beforeWaiting: () -> Unit = {}

    /** Runs on a close that ran out of time right before it gives up on the queue, so a test can hold it there. */
    internal var beforeGivingUp: () -> Unit = {}

    /** Runs on a close right before it takes the sink to close it, so a test can change the sink's state first. */
    internal var beforeCloseCall: () -> Unit = {}

    /** Runs on the worker right after it answered a close, so a test can ask for the next one then. */
    internal var afterCloseAnswered: () -> Unit = {}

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
        val state = shown(next)
        if (publishedState.value != state) publishedState.value = state
    }

    /**
     * Queues [entry] for the worker, or drops one by its [DropPolicy] when the queue is full. Never blocks: a wait for
     * room under [DropPolicy.Wait], unless not [mayWait], joins those the log call already has in [waits]. Returns
     * them, null for none.
     */
    internal fun offer(
        entry: LogEntry,
        waits: WaitsForRoom?,
        mayWait: Boolean,
        sent: Sent? = null,
    ): WaitsForRoom? {
        owner.failAt?.invoke(Logger.Step.OFFERING)
        val offered = queue.offer(entry, behindOwn = waits != null && waits.isWaitingFor(this), mayWait, sent)
        // Asked here rather than in the catch, which would have to load the class first, on what may be a full heap.
        val caller = offered as? Offered.Waiting
        // The queue has the entry from here on, so a failure costs no more than what mend repairs.
        try {
            when (offered) {
                is Offered.Outcome -> {
                    owner.failAt?.invoke(Logger.Step.QUEUED)
                    offeredWith(offered)
                }
                is Offered.Waiting -> {
                    wakeAgain()
                    return (waits ?: WaitsForRoom()).also { it.add(this, offered) }
                }
            }
        } catch (_: Throwable) {
            leaveUnsaid(offered)
            owner.isMendDue = true
            if (caller != null) leaveLine(caller)
        }
        return waits
    }

    /** Wakes a worker still asleep, as the wake for what fills the queue may have been lost. Never throws. */
    private fun wakeAgain() {
        try {
            if (worker.isAsleep) worker.signal()
        } catch (_: Throwable) {
            // Left due.
        }
    }

    /** Has the entry of [caller], whose log call cannot wait for room, wait for it no more. Never throws. */
    internal fun leaveLine(caller: Offered.Waiting) {
        val outcome = try {
            queue.leaveLine(caller) ?: return
        } catch (e: Throwable) {
            if (caller.isLost) countFailed(caller.time, e)
            return
        }
        try {
            offeredWith(outcome)
        } catch (_: Throwable) {
            leaveUnsaid(outcome)
            owner.isMendDue = true
        }
    }

    /** Runs as a log call is about to wait for room, so a test can fail it there as a full heap does. */
    internal fun beforeRoomWait() {
        owner.failAt?.invoke(Logger.Step.WAITING)
    }

    /** Waits until [caller] has room, or its entry or another is dropped. Where that fails it waits no more. */
    internal fun awaitRoom(caller: Offered.Waiting, start: TimeMark) {
        val outcome = try {
            queue.awaitRoom(caller, start)
        } catch (e: Throwable) {
            if (caller.isLost) countFailed(caller.time, e) else leaveLine(caller)
            return
        }
        try {
            offeredWith(outcome)
        } catch (_: Throwable) {
            leaveUnsaid(outcome)
            owner.isMendDue = true
        }
    }

    /**
     * The loss whose report failed, for the next mend to say. A field rather than an atomic, as [Logger.isMendDue]. Of
     * two at once one is enough, as a name is reported once.
     */
    @JvmField
    @Volatile
    internal var unsaidLoss: (() -> LossReport)? = null

    private val queueFull = {
        LossReport(LoggerReport.Loss.QueueFull(capacity), "drops entries: its queue of $capacity is full")
    }

    /** Leaves the report that [offered] asks for to the next mend. Inline, as the stack may have no room for a call. */
    @Suppress("NOTHING_TO_INLINE")
    private inline fun leaveUnsaid(offered: Offered) {
        // The queue says so of the first drop alone, so no later one would ask for the report.
        if (offered === Offered.Outcome.DroppedFirst) unsaidLoss = queueFull
    }

    /** Reports the loss that a failed call left unsaid, if there is one. Where this throws, it stays so. */
    internal fun reportUnsaidLoss() {
        val loss = unsaidLoss ?: return
        // Before the report, as another call may leave a loss of its own meanwhile.
        unsaidLoss = null
        try {
            val _ = owner.reportFirstDropLater(name, loss)
        } catch (e: Throwable) {
            unsaidLoss = loss
            throw e
        }
    }

    // The log calls that failed before the queue had their entry: how many foldFailed has yet to count, since when and
    // why. A full stack may have no room even for the call that adds to failedCalls. Those go by addWithoutRoom into
    // failedWithoutRoom, which withoutRoom guards, or into failedWithoutLock where even that has no room, so that two
    // threads there at the same moment may count as one. foldedWithoutRoom is how many of them foldFailed has counted.
    @JvmField
    internal val failedCalls: AtomicLong = AtomicLong(0)

    @JvmField
    internal val withoutRoom = Any()

    @JvmField
    internal var failedWithoutRoom = 0

    @JvmField
    internal var failedWithoutLock = 0

    @JvmField
    internal val failedSince = AtomicReference<Instant?>(null)

    @JvmField
    internal val failedWith = AtomicReference<Throwable?>(null)
    private var foldedWithoutRoom = 0

    /** Counts an entry logged at [time] whose log call failed with [thrown] before it was queued. Never throws. */
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun countFailed(time: Instant?, thrown: Throwable) {
        try {
            if (failedSince.load() == null) failedSince.store(time)
            failedWith.store(thrown)
            failedCalls += 1
        } catch (_: Throwable) {
            addWithoutRoom()
        }
    }

    /** Whether [foldOverflow] has something to move, read without [lock] since every write asks. */
    private val hasUnfolded: Boolean
        get() = queue.hasDropped.load() || hasFailedCalls || isHealthBehind

    // How many of the entries counted as dropped health does not show yet, by cause. Written under lock.
    private val fullNotInHealth = AtomicLong(0)
    private val endedNotInHealth = AtomicLong(0)
    private val callsNotInHealth = AtomicLong(0)

    private val isHealthBehind: Boolean
        get() = fullNotInHealth.load() != 0L || endedNotInHealth.load() != 0L || callsNotInHealth.load() != 0L

    private val hasFailedCalls: Boolean
        get() = failedCalls.load() != 0L || addedWithoutRoom() != foldedWithoutRoom

    /** Moves what [countFailed] counted into the pending gap and what the sink lost, and reports the first of it. */
    private fun foldFailed() {
        if (!hasFailedCalls) return
        val thrown = failedWith.load()
        lock.withLock {
            val calls = failedCalls.load()
            val inAllWithoutRoom = addedWithoutRoom()
            val count = calls + (inAllWithoutRoom - foldedWithoutRoom)
            if (count == 0L) return
            // Before the count is taken, as no later look would find it to report where this one fails.
            unsaidLoss = {
                LossReport(
                    LoggerReport.Loss.LogCallFailed(count, thrown),
                    "lost ${entries(count)} whose log call failed: $thrown",
                )
            }
            owner.isMendDue = true
            val now = now()
            val failed = Gap(count, failedSince.load() ?: now, now).plus(gap)
            failedSince.store(null)
            failedCalls -= calls
            foldedWithoutRoom = inAllWithoutRoom
            countLost(count)
            gap = failed
            callsNotInHealth += count
            showDropped()
        }
        if (isDone) owner.keepLateLoss(this)
        owner.failAt?.invoke(Logger.Step.REPORTING)
        reportUnsaidLoss()
    }

    private fun offeredWith(outcome: Offered.Outcome) {
        when (outcome) {
            Offered.Outcome.Queued -> Unit
            Offered.Outcome.ForIdleWorker -> worker.signal()
            Offered.Outcome.Dropped -> signalProgressLater()
            Offered.Outcome.DroppedAtEnd -> {
                signalProgressLater()
                owner.keepLateLoss(this)
            }
            Offered.Outcome.DroppedFirst -> {
                // Its worker may have been woken in vain, unless it waits for a retry.
                if (worker.isAsleep && lock.withLock { retryWaiting == null }) owner.isMendDue = true
                signalProgressLater()
                owner.failAt?.invoke(Logger.Step.REPORTING)
                val _ = owner.reportFirstDropLater(name, queueFull)
            }
        }
    }

    /** How many entries the sink lost since the last flush or close, but for those that close reported as pending. */
    internal fun takeLostSinceReport(): Long = lostSinceReport.exchange(0)

    /** Whether the next flush has a loss to report, that of a log call that failed and is not counted yet included. */
    internal val hasLossToReport: Boolean
        get() = lock.withLock { lostSinceReport.load() > 0 || hasFailedCalls }

    /** How many entries closes dropped since [wait] began. */
    internal fun droppedByCloseSince(wait: Wait): Long = lock.withLock { droppedByClose - wait.closeDrops }

    /** What the logger keeps of the sink's loss for the next flush, once the sink is done. Guarded by its lock. */
    internal val keptLosses = mutableListOf<KeptLoss>()

    /** How much of [lostInAll] the logger keeps for every later close. Guarded by its lock. */
    internal var keptLostInAll: Long = 0

    /** How many entries the sink lost since it was added, those a close dropped included. */
    internal val lostInAll: Long
        get() = lostSinceAdded.load() + lock.withLock { droppedByClose }

    /**
     * What a close that ended with [end] reports for this sink: its failure, then [SinkError.Lost] with every entry
     * lost since it was added. A flush after this reports only what is lost from now on, so this is for the thread
     * that returns the result: a close nobody waits for any more must leave the loss to the next flush.
     */
    internal fun closeErrors(end: CloseEnd): List<SinkError> {
        val closeDrops = end.closeDrops ?: lock.withLock { droppedByClose }
        lock.withLock { reportedAbandons = maxOf(reportedAbandons, end.abandon) }
        // Reset before reading: a loss racing this call then reaches the next flush as well, rather than no flush.
        lostSinceReport.store(0)
        val lost = lostSinceAdded.load() + closeDrops
        return listOfNotNull(end.failure, lost.takeIf { it > 0 }?.let(SinkError::Lost))
    }

    /** Counts entries [sink] lost by itself, such as the lines of a deleted file, in health and the next gap entry. */
    internal fun droppedBySink(lost: Gap) {
        countLost(lost.count)
        lock.withLock { gap = lost.plus(gap) }
        publishedHealth.update { it.losing(lost.count, DropCause.OTHER) }
        if (isDone) owner.keepLateLoss(this)
        owner.reportFirstDrop(name) {
            LossReport(LoggerReport.Loss.LostBySink(lost.count), "lost ${entries(lost.count)} it had taken")
        }
    }

    /** How many lines of this sink Node.js has taken but not written yet: none on any other platform. */
    internal val heldByNode: Int
        get() = nodeLines.values.sumOf { it.held }

    internal fun beginNodeWaits(): List<NodeLines.Wait> = nodeLines.values.map { it.beginWait() }

    /**
     * To call from the write that gave the line of [entry] to Node.js for [stream]. [ask] has Node.js call back once
     * it wrote that line, or with why it could not, and returns false where it cannot be asked.
     */
    internal fun givenToNode(
        entry: LogEntry,
        stream: Stream,
        ask: (answer: (WriteError?) -> Unit) -> Boolean,
    ) {
        val lines = nodeLines.getOrPut(stream) { NodeLines() }
        // Alone in its call it may come as a copy, from a sink that wraps another and changes entries.
        val gapEntry = gapBeingWritten?.takeIf { isGapAlone || it.entry === entry }
        lines.take()
        val isAsked = ask { error ->
            // Node.js would end the program with what this throws.
            try {
                try {
                    if (error != null) lostByNode(entry, gapEntry, SinkError.Dropped(error))
                } finally {
                    lines.answer()
                }
                if (isDone && heldByNode == 0) owner.pruneDone()
            } catch (_: Throwable) {
                owner.isMendDue = true
            }
        }
        if (!isAsked) lines.answer()
    }

    /** Counts [entry] as lost, though its write went well. A warning about dropped entries is written again instead. */
    private fun lostByNode(entry: LogEntry, gapEntry: GapEntry?, error: SinkError) {
        if (gapEntry == null) countLost(1)
        lock.withLock { gap = gapEntry?.gap?.plus(gap) ?: gap.plus(entry) }
        publishedHealth.update {
            it.losing(if (gapEntry == null) 1 else 0, DropCause.FAILED).copy(
                failures = it.failures + 1,
                lastError = error,
            )
        }
        if (isDone) owner.keepLateLoss(this)
        owner.reportFirstDrop(name) {
            LossReport(LoggerReport.Loss.NotWritten(error), "lost lines it had taken: ${printed(error)}")
        }
    }

    /** Reports what [what] threw while this sink rendered an entry, unless this sink reported the same before. */
    internal fun renderingThrew(what: String, thrown: Throwable) {
        reportThrowOnce(ThrowSource.RENDERING, "sink \"$name\" could not render $what", thrown, key = what)
    }

    /** Reports [thrown] with its stack trace, unless one of its class from [source] and [key] was reported before. */
    private fun reportThrowOnce(
        source: ThrowSource,
        message: String,
        thrown: Throwable,
        key: String = "",
    ) {
        val first = lock.withLock {
            val reported = throwReports.getOrPut(source) { mutableSetOf() }
            reported.size < MAX_THROW_REPORTS && reported.add("$key ${thrown::class}")
        }
        if (first) owner.reportThrow(message, thrown, from = this)
    }

    /** Whether a blocking close starts a send of this sink however little time it has, as it cannot wait for one. */
    internal val isSentByBlockingClose: Boolean
        get() = !hasThreads && suspending != null

    /**
     * [beginWait] for a close that has no time: drops what is queued before anything can wake the worker, so that no
     * write of it begins. Where the memory has no room for that, the worker still sleeps, and the queue is left to
     * [startClosing].
     */
    internal fun dropQueued(): Wait {
        foldForCaller()
        val wait = lock.withLock { newWait() }
        try {
            if (!wait.isOver) {
                val _ = dropQueue(wait)
            }
        } catch (_: Throwable) {
            // Left to startClosing.
        }
        return wait
    }

    /** Guarded by [lock]. */
    private fun newWait() = Wait(this, queue.newest, writesBegun.load(), droppedByClose)

    /** What a flush or close waits for, taken as it starts; it also cuts a Retry backoff short. */
    internal fun beginWait(): Wait {
        foldForCaller()
        val wait = lock.withLock { newWait().also { urgentUpTo.store(it.target) } }
        // A worker asleep behind entries may have been woken in vain, which no call can tell.
        if (queued == 0) wakeUp() else hurry()
        return wait
    }

    /**
     * Waits within [limit] for everything [wait] covers to be written or dropped; null once it is, or why not. With
     * [retryFailureEndsWait], a write that began after [wait] and fails under [SinkFailure.Retry] ends the wait with
     * [Pending.GaveUp]. A failure under [SinkFailure.Drop] holds up nothing behind it, so the wait goes on.
     */
    internal suspend fun awaitDrained(wait: Wait, limit: WaitLimit, retryFailureEndsWait: Boolean): Pending? {
        beforeWaiting()
        if (isSettled(wait.target)) return null
        val failureEndsWait = retryFailureEndsWait && onFailure is SinkFailure.Retry
        if (limit.deadline.hasNotPassedNow()) {
            // The caller's wake-up may have failed on a full heap, and the worker may sleep for longer than this waits.
            if (owner.isMendDue) mendWorker()
            whileWaiting {
                whileTaking(limit) { isSettled(wait.target) || (failureEndsWait && hasFailedSince(wait)) }
            }
        }
        if (isSettled(wait.target)) return null
        foldForCaller()
        return stillPending(hasFailed = failureEndsWait && hasFailedSince(wait))
    }

    /** Waits until [isOver], for as long as [limit] gives a sink that takes a step now and then. */
    private suspend fun whileTaking(limit: WaitLimit, isOver: () -> Boolean) {
        var steps = stepsTaken.load()
        var lastStep = TimeSource.Monotonic.markNow()
        fun lookForStep() {
            val stepsNow = stepsTaken.load()
            if (stepsNow == steps) return
            steps = stepsNow
            lastStep = TimeSource.Monotonic.markNow()
        }
        do {
            val seen = withTimeoutOrNull(limit.leftSince(lastStep)) {
                progress.first {
                    lookForStep()
                    isOver()
                }
            }
            // A transform signals no progress, and a step just before the time was up may not have been seen.
            lookForStep()
        } while (seen == null && limit.leftSince(lastStep).isPositive())
    }

    /** Whether a write that began after [wait] failed. */
    private fun hasFailedSince(wait: Wait): Boolean = newestFailedWrite.load() > wait.writesBegun

    private fun stillPending(hasFailed: Boolean): Pending {
        val failure = if (hasFailed) publishedHealth.value.lastError else null
        return if (failure != null) Pending.GaveUp(queued, failure) else Pending.TimedOut(queued)
    }

    /**
     * Writes everything [wait] covers on the calling thread, which cannot wait for the worker, until [deadline]; null
     * once it is written or dropped, or why not. A write failing under [SinkFailure.Retry] is tried once more at once;
     * failing again it ends this, and its entries wait for the worker's next retry. For a suspending sink see
     * [startSending]. When the caller's stack has no room to write, every sink is left to its worker, which [beginWait]
     * woke.
     */
    internal fun writeHere(wait: Wait, deadline: TimeMark): Pending? {
        if (!isSettled(wait.target) && !hasRoomToWrite()) return Pending.TimedOut(queued)
        return whileWaiting { writeUnchecked(wait, deadline) }
    }

    /**
     * Has the worker of a suspending sink go on here until the send of what [wait] covers waits for something, such as
     * the network, so that it is under way when the caller returns. Sends that end without waiting are followed by the
     * next until [deadline], or until one fails under [SinkFailure.Retry]. A send under way before is not waited for.
     */
    private fun startSending(wait: Wait, deadline: TimeMark) {
        try {
            while (!isSettled(wait.target)) {
                // A write counts as begun before its send has, which takes the worker's next piece.
                val hasSent = writesBegun.load() > wait.writesBegun && sending.load() != null
                if (hasSent && deadline.hasPassedNow() || hasToRetry(wait) || !worker.runNext()) return
            }
        } catch (_: Throwable) {
            // The worker goes on by itself, or the next call puts another in its place.
            owner.isMendDue = true
        }
    }

    /** Whether a write that began after [wait] failed and is to be tried again. */
    private fun hasToRetry(wait: Wait): Boolean = onFailure is SinkFailure.Retry && hasFailedSince(wait)

    /** [writeHere] once there is room, as a second look a call deeper could find too little and lose the queue. */
    private fun writeUnchecked(wait: Wait, deadline: TimeMark): Pending? {
        if (suspending != null) {
            startSending(wait, deadline)
            if (!isSettled(wait.target)) return stillPending(hasFailed = hasToRetry(wait))
        }
        // TODO: relies on Kotlin/JS and Kotlin/Wasm running on one thread, so nothing else writes at the same moment;
        //  check it again when Kotlin/Wasm gets threads that share objects.
        // The sink's handle before this one may still be calling it.
        val isBusy = predecessor?.isCompleted == false
        while (!isSettled(wait.target)) {
            if (isBusy || deadline.hasPassedNow()) return Pending.TimedOut(queued)
            try {
                val batch = nextBatch() ?: break
                if (tryToWrite(batch)) continue
                retryWaiting = null
                if (!tryToWrite(batch)) {
                    val failure = publishedHealth.value.lastError
                    return if (failure == null) Pending.TimedOut(queued) else Pending.GaveUp(queued, failure)
                }
            } catch (e: Throwable) {
                // As the worker does, or the batch would count as being written for good.
                val lost = work.recover(e)
                work.reportFailure(e, lost)
                // With nothing taken off the queue it could fail the same way until the deadline.
                if (lost == 0) return Pending.TimedOut(queued)
            }
        }
        foldOverflow()
        return null
    }

    /**
     * Waits within [limit] for everything [wait] covers, drops what is left, and has the worker close the sink; with
     * [once], not again if nothing was written since its last close. On a thread of the logger's own, so nothing the
     * sink does holds up another sink's close. The close was called from inside calls into [callers].
     */
    internal fun startClosing(
        wait: Wait,
        limit: WaitLimit,
        once: Boolean,
        callers: List<InstalledSink>,
    ): Deferred<CloseEnd> {
        owner.failAt?.invoke(Logger.Step.CLOSING)
        return scope.asyncWithRoom {
            val drained = awaitDrained(wait, limit, retryFailureEndsWait = false) == null && wait.giveUp == null
            // What the sink's own close gets: a sink given up on has had its time.
            val left = if (drained) minOf(-limit.deadline.elapsedNow(), limit.idle) else Duration.ZERO
            val rest = WaitLimit(left, limit.idle)
            // Without the limits below, which another sink's write could use up on the one thread there is.
            if (!hasThreads && suspending == null) {
                return@asyncWithRoom closeHere(wait, rest, once, callers, isOnCallersStack = false)
            }
            if (!drained) beforeGivingUp()
            val givenUp = if (drained) null else giveUpQueue(wait) { target -> awaitSettled(target, rest.deadline) }
            beforeCloseCall()
            val request = requestClose(once, callers, rest.deadline)
            val end = TimeSource.Monotonic.markNow() + maxOf(-rest.deadline.elapsedNow(), CLOSE_GRACE)
            // A write still running has had its time already.
            if (givenUp?.isWriteRunning != true) {
                val _ = withTimeoutOrNull(-end.elapsedNow()) { request.outcome.first { it != null } }
            }
            // Mostly the last thing an app does, which must not end before the line is out.
            givenUp?.report?.let { report -> withTimeoutOrNull(-end.elapsedNow()) { report.join() } }
            endOf(wait, request.outcome.value)
        }
    }

    /** Whether what a sink's first write or close loads fits on the caller's stack, which the worker's always does. */
    private fun hasRoomToWrite(): Boolean = try {
        makeRoomForRendering()
        true
    } catch (_: Throwable) {
        false
    }

    /**
     * [startClosing] where a thread cannot wait: writes and closes on this one. For a suspending sink this only starts
     * the send, as [startSending] does, and [startClosing] does the rest behind the caller's back: what is not sent yet
     * is reported as pending, goes out while the program runs, and is dropped once [limit] is over, since a sink that goes
     * on failing would keep Node running for ever. Any other sink is left to it too when the caller's stack is nearly
     * full.
     */
    internal fun closeHere(
        wait: Wait,
        limit: WaitLimit,
        once: Boolean,
        callers: List<InstalledSink>,
        isOnCallersStack: Boolean = true,
    ): CloseEnd {
        if (suspending != null || isOnCallersStack && !hasRoomToWrite()) {
            if (suspending != null && hasRoomToWrite()) whileWaiting { startSending(wait, limit.deadline) }
            // A wait of its own, as cutting off this one says that nobody gives up on anything any more.
            val rest = Wait(this, wait.target, wait.writesBegun, wait.closeDrops).also {
                it.giveUp = wait.giveUp
            }
            val _ = startClosing(rest, limit, once, callers)
            return if (suspending != null && queued == 0) CloseEnd(this, failure = null) else cutOff(wait)
        }
        val drained = wait.giveUp == null &&
            (isSettled(wait.target) || whileWaiting { writeUnchecked(wait, limit.deadline) } == null)
        if (!drained) {
            val _ = giveUpQueue(wait) {}
        }
        beforeCloseCall()
        val request = requestClose(once, callers, limit.deadline)
        // The sink's handle before this one may still be calling it.
        if (predecessor?.isCompleted != false) {
            try {
                closeIfRequested()
            } catch (e: Throwable) {
                // As the worker does.
                work.reportFailure(e, work.recover(e))
            }
        }
        return endOf(wait, request.outcome.value)
    }

    /**
     * How a close that waited as [wait] ended, with [outcome] from the worker, or null for none in time. One that ran
     * out of time reports as pending what is not written yet and what closes dropped since it began; every other drop
     * of a close is lost.
     */
    private fun endOf(wait: Wait, outcome: CloseOutcome?): CloseEnd {
        // Read before lock, which the stall watch takes while it holds lifeLock.
        val isOutOfTime = outcome == null && !isAbandoned
        return lock.withLock {
            val giveUp = wait.giveUp
            // Until it gives up, a close reports everything queued, the entries logged since it began included.
            val unwritten = when {
                giveUp != null -> queue.unsettled(giveUp.target)
                wait.isCutOff -> queued
                else -> 0
            }
            val pending = (droppedByClose - wait.closeDrops).toInt() + unwritten
            if (isOutOfTime || giveUp != null && pending > 0) {
                CloseEnd(this, SinkError.TimedOut(pending), wait.closeDrops, giveUp?.abandon ?: 0)
            } else {
                val failure = (outcome as? CloseOutcome.Closed)?.result?.errorOrNull()
                CloseEnd(this, failure, closeDrops = droppedByClose)
            }
        }
    }

    /** [endOf] a close whose caller no longer waits for what it started, which then gives up on nothing any more. */
    internal fun cutOff(wait: Wait): CloseEnd {
        lock.withLock { wait.isCutOff = true }
        return endOf(wait, outcome = null)
    }

    /** Whether the worker sleeps, or is yet to run, for a test. */
    internal val isAsleep: Boolean
        get() = worker.isAsleep

    /** Whether a close waits for the worker to make it, for a test. */
    internal val isCloseAsked: Boolean
        get() = closeRequest.load() != null

    /** How many log calls wait for room in the queue right now, for a test. */
    internal val waitingCalls: Int
        get() = queue.waitingCalls

    /** Whether a flush or close waits for this sink right now, for a test. */
    internal val isWaitedFor: Boolean
        get() = waiters.load() > 0

    private fun isSettled(target: Long): Boolean = queue.isSettled(target)

    private suspend fun awaitSettled(target: Long, deadline: TimeMark) {
        val _ = whileWaiting { withTimeoutOrNull(-deadline.elapsedNow()) { progress.first { isSettled(target) } } }
    }

    /**
     * Runs [block] counted as a waiter, so every entry settled meanwhile bumps [progress] and the pause of a
     * [SinkFailure.Retry] does not grow.
     */
    private inline fun <T> whileWaiting(block: () -> T): T {
        waiters += 1
        try {
            return block()
        } finally {
            waiters -= 1
        }
    }

    /**
     * Drops every entry still queued and those the worker is retrying, then wakes the worker. A batch it took already
     * is dropped by [loseToClose], unless its write has begun. Null when [wait] was cut off before: its caller has its
     * result, and what is queued may still be written.
     */
    private fun dropQueue(wait: Wait): GiveUp? {
        // Counted in the step that takes them out, so a close finding the queue empty finds them in droppedByClose.
        val giveUp = lock.withLock {
            if (wait.isCutOff) return null
            val giveUp = GiveUp(queue.newest, abandons + 1, dropsBefore = droppedByClose)
            queue.drain { countDropped(it, DropCause.CLOSED, byClose = true) }
            abandons = giveUp.abandon
            wait.giveUp = giveUp
            retryWaiting?.let { batch ->
                // Counted first, so where that fails it still waits for its retry.
                countDropped(batch.entries.load(), DropCause.CLOSED, byClose = true)
                retryWaiting = null
                queue.settle(batch)
                takenFromRetry += batch
            }
            giveUp
        }
        signalProgress()
        wakeUp()
        return giveUp
    }

    /**
     * Gives up on what is queued, unless [wait] did so as it began, and waits in [settleOrGiveUp] for a write under
     * way. One still running after that is left to land, or is dropped once it fails. Null where [dropQueue] says so.
     */
    private inline fun giveUpQueue(wait: Wait, settleOrGiveUp: (target: Long) -> Unit): GivenUp? {
        val giveUp = wait.giveUp ?: dropQueue(wait) ?: return null
        val target = giveUp.target
        afterAbandonWake()
        if (!isSettled(target)) settleOrGiveUp(target)
        var dropped = 0L
        var running = 0
        lock.withLock {
            dropped = droppedByClose - giveUp.dropsBefore
            running = queue.unsettled(target)
        }
        // A failing sink has said so on standard error already.
        val report = if (dropped > 0 && publishedHealth.value.failingSince == null) {
            owner.reportFirstDropLater(name) {
                LossReport(
                    LoggerReport.Loss.CloseTimedOut(dropped),
                    "dropped ${entries(dropped)}: a close ran out of time",
                )
            }
        } else {
            null
        }
        return GivenUp(isWriteRunning = running > 0, report)
    }

    /** What giving up on the queue left: the line that says so, if one is due, and whether a write still runs. */
    private class GivenUp(val isWriteRunning: Boolean, val report: Job?)

    /**
     * Waits for a retry, unless a close gave up on the queue while this write ran: then the entries that just failed
     * are its drop, dropped and settled here.
     */
    private fun beginRetryWait(batch: Batch): Boolean {
        // Before lock, as it takes lifeLock. A removal that comes later wakes the worker, which starts the pauses over.
        val isDraining = drainingDeadline() != null
        return lock.withLock {
            if (closeGaveUpSince(batch.abandonsBefore)) {
                loseAll(batch, DropCause.CLOSED, byClose = true)
                true
            } else {
                batch.retryAt = TimeSource.Monotonic.markNow() + nextPause(isDraining)
                retryWaiting = batch
                false
            }
        }
    }

    /** How long to wait for the retry after the failure that is now counted. Guarded by [lock]. */
    private fun nextPause(isDraining: Boolean): Duration {
        if (onFailure !is SinkFailure.Retry || onFailure.atMost == null) return onFailure.backoff
        // A flush or close has only so much time, and so has a removed sink.
        if (waiters.load() > 0 || isDraining) failedInARow.store(0)
        return onFailure.pauseAfter(failedInARow.fetchAndAdd(1), spread = Random.nextDouble())
    }

    /**
     * Guarded by [lock]: whether a close gave up on the queue since [abandonsBefore]. Told by a count that only grows:
     * a mark that such a close had to take back would stay for good where a full heap ends it halfway.
     */
    private fun closeGaveUpSince(abandonsBefore: Long): Boolean = abandons != abandonsBefore

    /**
     * Ends the retry wait of [batch]: false when a close dropped it meanwhile or [writeHere] took it over. Otherwise it
     * notes the close count the retry starts from, in the step in which the entries leave a close's reach.
     */
    private fun endRetryWait(batch: Batch): Boolean = lock.withLock {
        if (retryWaiting !== batch) return false
        retryWaiting = null
        batch.abandonsBefore = abandons
        true
    }

    /** The batch [writeHere] left to be retried, or else the next from the queue. */
    private fun nextBatch(): Batch? {
        val limit = suspending?.batch ?: if (batches == null) 1 else MAX_BATCH
        // The count in the same step, so a close that gives up is either too early for this batch or seen by it.
        return lock.withLock {
            val batch = retryWaiting ?: queue.take(limit)
            retryWaiting = null
            batch?.also { it.abandonsBefore = abandons }
        }
    }

    /**
     * Waits for more entries to send with those queued, until there is a full batch, the sink's gather time is over or
     * a flush, a close or the sink's removal wants them sent. False when none waits: one that comes after that look is
     * then for the next round to gather, not to be sent alone.
     */
    private suspend fun gather(sink: SuspendingSink, bed: Mailbox<Unit>): Boolean {
        if (!sink.gather.isPositive()) return true
        if (retryWaiting == null && queue.isIdle()) {
            gatherEnd = null
            return false
        }
        val end = gatherEnd ?: (TimeSource.Monotonic.markNow() + sink.gather).also { gatherEnd = it }
        while (isGathering(sink) && end.hasNotPassedNow()) {
            worker.sleep(bed) {
                val _ = withTimeoutOrNull(-end.elapsedNow()) { bed.take() }
            }
        }
        gatherEnd = null
        return true
    }

    private fun isGathering(sink: SuspendingSink): Boolean =
        retryWaiting == null &&
            closeRequest.load() == null &&
            isSettled(urgentUpTo.load()) &&
            drainingDeadline() == null &&
            queue.isGathering(sink.batch)

    /** Tells the sink of each batch a close dropped while it waited for its retry. */
    private fun giveUpTakenFromRetry() {
        if (takenFromRetry.isEmpty()) return
        val taken = lock.withLock {
            takenFromRetry.toList().also { takenFromRetry.clear() }
        }
        taken.forEach { giveUpInSink(it) }
    }

    /** Has the worker look at once at what changed. Never throws, as [hurry] does not. */
    private fun wakeUp() {
        wakes += 1
        try {
            worker.signal()
        } catch (_: Throwable) {
            // Left due.
        }
    }

    /** Writes [batch], again after each backoff under [SinkFailure.Retry], until it is written, lost or taken over. */
    private suspend fun deliver(batch: Batch, bed: Mailbox<Unit>) {
        while (true) {
            val isSettled = if (suspending == null) {
                tryToWrite(batch)
            } else {
                tryOnce(batch) { call -> attemptToSend(suspending, batch, call) }
            }
            if (isSettled) return
            awaitRetry(batch, bed)
            if (!endRetryWait(batch)) return
            closeAsAsked()
        }
    }

    /**
     * Writes [batch] once, unless the sink is in a [SinkFailure.Drop] backoff or has given up. True once its entries
     * are written or lost, false when they now wait for a retry.
     */
    private fun tryToWrite(batch: Batch): Boolean = tryOnce(batch) { call -> attempt(batch, call) }

    /** [tryToWrite] with [attempt] as the call into the sink; inline, so that one may suspend where this is called. */
    private inline fun tryOnce(batch: Batch, attempt: (SinkCall) -> SinkError?): Boolean {
        batch.wakesBefore = wakes.load()
        batch.beginTry()
        if (hasUnfolded) foldOverflow()
        if (droppingUntil?.hasNotPassedNow() == true || hasGivenUp()) {
            loseAll(batch, if (hasGivenUp()) DropCause.CLOSED else DropCause.FAILED)
            return true
        }

        val call = SinkCall(batch, writeStep, owner.callClock.load())
        if (!beginCall(call)) {
            // Let go of in a close between two tries, which counted it.
            if (batch.isTransformed) giveUpInSink(batch)
            return true
        }
        val isRetry = batch.isTransformed
        if (!isRetry && !transform(batch, call)) return true
        if (batch.size == 0) {
            // Nothing was written, so this is no recovery of a failing sink either.
            if (endCall(call)) settle(batch)
            return true
        }
        owner.failAt?.invoke(Logger.Step.WRITING)
        val error = attempt(call)
        if (batch.isLostToClose) {
            val _ = endCall(call)
            if (isRetry) giveUpInSink(batch)
            return true
        }
        if (error != null && !isAbandoned) {
            callingSink { if (error is SinkError.Rejected) rejected(error) else failed(error, isWrite = true) }
        }
        if (!endCall(call)) {
            giveUpInSink(batch)
            return true
        }
        if (error == null) {
            written(batch)
            return true
        }
        return dropOrRetry(batch, error)
    }

    private fun written(batch: Batch) {
        if (failedInARow.load() != 0) failedInARow.store(0)
        stepsTaken += 1
        recovered()
        settle(batch)
    }

    /** Notes that the sink took something. */
    private fun recovered() {
        if (publishedHealth.value.failingSince != null) publishedHealth.update { it.copy(failingSince = null) }
        // What was dropped while this write ran counts before the write does as a recovery.
        if (hasUnfolded) foldOverflow()
        owner.wroteSuccessfully(name)
    }

    /**
     * Does with [batch], whose write failed with [error], what [onFailure] says: true once it is lost, false when it is
     * retried. A rejected one is lost either way, or of it the entries the error names, and starts no backoff: the
     * sink works, only not for these entries.
     */
    private fun dropOrRetry(batch: Batch, error: SinkError): Boolean {
        if (error is SinkError.Rejected) {
            failedInARow.store(0)
            stepsTaken += 1
            val lost = batch.notTaken()
            loseFailed(batch, lost, DropCause.REJECTED)
            if (lost.size < batch.size) recovered()
            if (lost.isNotEmpty()) giveUpInSink(lost)
            return true
        } else {
            when (onFailure) {
                is SinkFailure.Retry ->
                    if (drainingDeadline()?.hasPassedNow() == true) {
                        giveUp(batch)
                    } else if (!beginRetryWait(batch)) {
                        return false
                    }
                is SinkFailure.Drop -> {
                    droppingUntil = TimeSource.Monotonic.markNow() + onFailure.backoff
                    loseFailed(batch, batch.entries.load(), DropCause.FAILED)
                }
            }
        }
        giveUpInSink(batch)
        return true
    }

    /** Ends [batch] and loses [lost] of it, whose write failed: to a close, if one gave up on the queue meanwhile. */
    private fun loseFailed(batch: Batch, lost: List<LogEntry>, cause: DropCause) =
        lose(batch, lost, cause, byClose = lock.withLock { closeGaveUpSince(batch.abandonsBefore) })

    /**
     * Leaves in [batch] what the sink's transform makes of its entries. One it throws on is lost at once, as sending it
     * unchanged could give away what it was to remove. False when the sink was let go of meanwhile, the batch with it.
     */
    private fun transform(batch: Batch, call: SinkCall): Boolean {
        val change = transform.load()
        if (change == null) {
            batch.transformedTo(batch.entries.load())
            return true
        }
        val lost = mutableListOf<LogEntry>()
        // As inside a write, so an entry it logs does not come back to this sink.
        val changed = callingSink {
            batch.entries.load().mapNotNull { entry ->
                if (!goOnWith(call, SinkCall.Step.TRANSFORM)) return false
                try {
                    change(entry)?.takeIf { it.level != LogLevel.OFF }?.let { withTextKeys(it) }
                } catch (e: Throwable) {
                    lost += entry
                    reportThrowOnce(ThrowSource.TRANSFORM, "sink \"$name\" drops entries its transform throws on", e)
                    null
                }.also { stepsTaken += 1 }
            }
        }
        if (!goOnWith(call, writeStep)) return false
        return lock.withLock {
            if (queue.unsettledBatch !== batch) return false
            countDropped(
                lost,
                DropCause.OTHER,
                byClose = closeGaveUpSince(batch.abandonsBefore),
                isReported = reportedAbandons > batch.abandonsBefore,
            )
            batch.transformedTo(changed)
            true
        }
    }

    private fun withTextKeys(entry: LogEntry): LogEntry {
        val fields = try {
            entry.fields.withTextKeys()
        } catch (e: Throwable) {
            reportThrowOnce(ThrowSource.TRANSFORMED_FIELDS, "sink \"$name\" cannot read its transform's fields", e)
            fieldsThrew(e)
        }
        return if (fields === entry.fields) entry else entry.copy(fields = fields)
    }

    /**
     * Waits until [batch] is to be tried again, or less once a flush, a close or the sink's removal came since its
     * write began, or until the retire deadline.
     */
    private suspend fun awaitRetry(batch: Batch, bed: Mailbox<Unit>) {
        // delay(ZERO) returns without suspending, which would spin past a cancelled worker.
        if (!onFailure.firstPause.isPositive()) {
            yield()
            return worker.requirePlace(bed)
        }
        val left = batch.retryAt?.let { -it.elapsedNow() } ?: return
        val limit = drainingDeadline()?.let { minOf(left, -it.elapsedNow()) } ?: left
        worker.sleep(bed) {
            withinLimit(limit) {
                while (wakes.load() == batch.wakesBefore && worker.isAsleepOn(bed)) bed.take()
            }
        }
        // The flush or close that woke it may not be counted as waiting yet when the next try fails.
        if (wakes.load() != batch.wakesBefore) failedInARow.store(0)
    }

    /**
     * Tells a [BatchSink] that a batch it failed on will not be handed to it again. Always after the batch is
     * settled, which a close or the stall watch may do on its own thread without waiting for the worker.
     */
    private fun giveUpInSink(batch: Batch) = giveUpInSink(batch.entries.load())

    private fun giveUpInSink(entries: List<LogEntry>) {
        val sink = batches ?: return
        callingSink {
            try {
                sink.givenUp(entries)
            } catch (e: Throwable) {
                // Once per class: givenUp follows every failed batch, so a sink throwing there would flood the report.
                reportThrowOnce(ThrowSource.GIVEN_UP, "sink \"$name\" threw from givenUp", e)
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
    private fun giveUp(batch: Batch) {
        gaveUpOn = lifeLock.withLock { (life as? Life.Running.Draining)?.removal ?: -1 }
        loseAll(batch, DropCause.CLOSED)
    }

    /** The removal's give-up deadline while the sink is Draining, else null. */
    private fun drainingDeadline(): TimeMark? = (currentLife as? Life.Running.Draining)?.deadline

    /** Marks [call] as running, so the stall watch can abandon it; false once the sink was abandoned. */
    private fun beginCall(call: SinkCall): Boolean {
        val draining = lifeLock.withLock {
            val running = life as? Life.Running ?: return false
            moveTo(running.withCall(call))
            running is Life.Running.Draining
        }
        if (draining) {
            callStarts.load().put(Unit)
        }
        return true
    }

    /** Gives [call] its whole time again for its next [step]; false once the stall watch has abandoned it. */
    private fun goOnWith(call: SinkCall, step: SinkCall.Step): Boolean = lifeLock.withLock {
        if ((life as? Life.Running)?.call !== call) return false
        call.goOnWith(step)
        true
    }

    /** False when the stall watch abandoned [call] while it ran, and has counted its entries as lost. */
    private fun endCall(call: SinkCall): Boolean = lifeLock.withLock {
        val running = life as? Life.Running
        if (running?.call !== call) return false
        moveTo(running.withCall(null))
        true
    }

    /** Abandons the [removal]th removal once a call, whose start [starts] tells, has run for [timeout]. */
    private suspend fun watchCalls(
        timeout: Duration,
        removal: Long,
        starts: Mailbox<Unit>,
    ) {
        val job = currentCoroutineContext().job
        var hasFailed = false
        while (true) {
            try {
                if (hasFailed) pauseAfterFailure { !job.isActive }
                hasFailed = false
                val draining = currentLife as? Life.Running.Draining
                if (draining?.removal != removal) return
                val call = draining.call
                if (call == null) {
                    owner.failAt?.invoke(Logger.Step.WATCHING)
                    starts.take()
                    continue
                }
                val left = lifeLock.withLock { timeout - call.started.elapsedNow() }
                if (left.isPositive()) delay(left) else if (abandonIfRunning(call, timeout, removal)) return
            } catch (e: Throwable) {
                job.ensureActive()
                // It broke while letting go of the sink, and there is nothing left to watch.
                if ((currentLife as? Life.Running.Draining)?.removal != removal) throw e
                // As on a full heap. A sink nobody watches would hold up each flush once a call hangs.
                hasFailed = true
            }
        }
    }

    /**
     * Lets go of a removed sink whose [call] is still running: the entries the worker took, which may wait for a retry
     * while the call is a close, and those still queued are lost, and the sink is [SinkState.Done.Abandoned]. False
     * when [call] has returned or gone on to its next step meanwhile.
     */
    private fun abandonIfRunning(
        call: SinkCall,
        timeout: Duration,
        removal: Long,
    ): Boolean {
        val lost = lifeLock.withLock {
            val draining = life as? Life.Running.Draining
            if (draining?.removal != removal) return true
            if (draining.call !== call || call.started.elapsedNow() < timeout) return false
            val taken = lock.withLock {
                retryWaiting?.let { takenFromRetry += it }
                retryWaiting = null
                settleOrLose(DropCause.CLOSED)
            }
            val lost = taken + queue.end()
            signalProgress()
            moveTo(Life.Done.Abandoned)
            stallWatch = null
            lost
        }
        endCloseRequests(CloseOutcome.Abandoned)
        // An abandoned call takes no further step, so this reads what it hangs in.
        val hungIn = call.step.text
        // Before the logger lets go of the sink, and with it of what was reported under its name.
        val _ = owner.reportFirstDropLater(name) {
            LossReport(
                LoggerReport.Loss.Abandoned(lost.toLong()),
                "was let go of in a $hungIn that does not return: ${entries(lost.toLong())} lost",
            )
        }
        owner.pruneDone()
        return true
    }

    private fun hasGivenUp(): Boolean =
        gaveUpOn >= 0 && (currentLife as? Life.Running.Draining)?.removal == gaveUpOn

    private fun isDrainedAndRetired(): Boolean = lifeLock.withLock { isDrainedAndRetiredLocked() }

    private fun isDrainedAndRetiredLocked(): Boolean =
        life is Life.Running.Draining && openLists.isEmpty() && queued == 0

    /**
     * Closes a removed sink that drained and, unless it was added back meanwhile, ends its removal: false then. Also
     * false when it was abandoned in that close. For [gapFailure] see [closeSink].
     */
    private fun closeForGood(gapFailure: SinkError?): Boolean {
        val outcome = callClose(once = true, gapFailure = gapFailure) as? CloseOutcome.Closed ?: return false
        val finished = callingSink {
            val finished = lifeLock.withLock {
                isDrainedAndRetiredLocked().also { isLast ->
                    if (isLast) {
                        // Nothing comes any more, but an entry that did would otherwise wait here for ever.
                        val _ = queue.end()
                        moveTo(Life.ClosingForGood)
                    }
                }
            }
            if (finished) {
                giveUpFailedGapEntry()
                lifeLock.withLock {
                    moveTo(Life.Done.Closed(outcome.result.errorOrNull()))
                    stallWatch?.cancel()
                    stallWatch = null
                }
            }
            finished
        }
        if (finished) endCloseRequests(outcome)
        afterRetiringClose()
        if (finished) owner.pruneDone()
        return finished
    }

    /**
     * Closes the sink, asked for from inside calls into [callers], or finds it abandoned in that close. For
     * [gapFailure] see [closeSink].
     */
    private fun callClose(
        once: Boolean,
        callers: Set<InstalledSink> = emptySet(),
        gapFailure: SinkError? = null,
    ): CloseOutcome {
        val call = SinkCall(batch = null, SinkCall.Step.CLOSE, owner.callClock.load())
        if (!beginCall(call)) return CloseOutcome.Abandoned
        val closed = closeSink(once, callers, call, gapFailure)
        return if (endCall(call)) CloseOutcome.Closed(closed) else CloseOutcome.Abandoned
    }

    /**
     * Writes the gap entry that failed before, or else the gap left by dropped entries if one is due, then [batch]: a
     * [BatchSink] in one call with the gap first, any other sink one entry at a time. One that [hasRejected] a call
     * gets the gap in a call of its own, and one that rejects both together the batch once more without it. Returns why
     * that failed, or null.
     */
    private fun attempt(batch: Batch, call: SinkCall): SinkError? = callingSink {
        writesBegun += 1
        val gapEntry = takeGapEntryIfDue() ?: return@callingSink writeEntries(batch)
        val isAlone = batches == null || hasRejected
        val error = if (isAlone) writeGapEntry(gapEntry) else writeEntries(batch, gapEntry)
        if (batch.isLostToClose) return@callingSink null.also { keepUnsent(gapEntry) }
        gapWritten(gapEntry, error.about(gapEntry))
        if (goesOnAfterGap(error, isAlone, call, SinkCall.Step.WRITE)) writeEntries(batch) else error
    }

    /** Writes [batch] in one call, behind [gapEntry] if there is one, unless a close dropped it. */
    private fun writeEntries(batch: Batch, gapEntry: GapEntry? = null): SinkError? {
        if (loseToClose(batch)) return null
        val error = if (batches == null) {
            val entries = batch.entries.load()
            writing(entries) { sink.write(entries.single(), publishedConfig.value) }
        } else {
            writeBatch(batches, batch.entries.load(), gapEntry)
        }
        batch.answered(error)
        owner.failAt?.invoke(Logger.Step.WROTE)
        return error
    }

    /** Has [gapEntry], whose call a close stopped before it began, written later. */
    private fun keepUnsent(gapEntry: GapEntry) = lock.withLock { failedGapEntry = gapEntry }

    /**
     * Whether [call] goes on to a [step] with the entries behind a gap entry, whose own call ended with [gapError]. So
     * it does when the sink rejected that call, which may be the fault of the gap entry, or with that one [isAlone]
     * once it is written. False too once abandoned.
     */
    private fun goesOnAfterGap(
        gapError: SinkError?,
        isAlone: Boolean,
        call: SinkCall,
        step: SinkCall.Step,
    ): Boolean {
        // A sink that named what it refused of both together has taken the rest, which must not go out twice.
        val goesOn = when (gapError) {
            null -> isAlone
            is SinkError.Rejected -> isAlone || gapError.entries == null
            else -> false
        }
        if (!goesOn) return false
        if (!goOnWith(call, step)) return false
        if (gapError is SinkError.Rejected) callingSink { rejected(gapError) }
        return true
    }

    /**
     * [attempt] for a sink that suspends. The gap entry goes first in the same call, or in one of its own before a full
     * batch, so no call is given more than the sink asked for, and for a sink that [hasRejected] a call. One that
     * rejects both together gets the batch once more without it.
     */
    private suspend fun attemptToSend(
        sink: SuspendingSink,
        batch: Batch,
        call: SinkCall,
    ): SinkError? {
        writesBegun += 1
        warnUntil = null
        val gapEntry = takeGapEntryIfDue() ?: return send(sink, batch.entries.load(), batch)
        val isAlone = hasRejected || batch.size >= sink.batch
        val error = if (isAlone) {
            send(sink, listOf(gapEntry.entry), gapEntry = gapEntry)
        } else {
            send(sink, listOf(gapEntry.entry) + batch.entries.load(), batch, gapEntry)
        }
        if (batch.isLostToClose) return null.also { keepUnsent(gapEntry) }
        gapWritten(gapEntry, error.about(gapEntry))
        if (!goesOnAfterGap(error, isAlone, call, SinkCall.Step.SEND)) return error
        return send(sink, batch.entries.load(), batch)
    }

    /** This error of a call with [gapEntry] in it, or null when it is a rejection that names only other entries. */
    private fun SinkError?.about(gapEntry: GapEntry): SinkError? =
        takeUnless { it is SinkError.Rejected && it.entries != null && !gapEntry.entry.isIn(it.entries) }

    /**
     * To ask right before each call with [batch]: drops it if a close gave up on the queue since it was taken. Marks it
     * as [Batch.isLostToClose] then, and there must be no such call.
     */
    private fun loseToClose(batch: Batch): Boolean = lock.withLock {
        if (!closeGaveUpSince(batch.abandonsBefore)) return false
        // The stall watch may have settled and counted it.
        if (queue.unsettledBatch === batch) loseAll(batch, DropCause.CLOSED, byClose = true)
        batch.isLostToClose = true
        true
    }

    /** What [writeGap] does before a close, for a sink that suspends, unless the time for it is over. */
    private suspend fun sendGap(sink: SuspendingSink): SinkError? {
        if (warnUntil?.hasPassedNow() == true) return null
        takeFailedGapEntry()?.let { failed -> sendGapEntry(sink, failed)?.let { return it } }
        if (warnUntil?.hasPassedNow() == true) return null
        return takeGapEntry()?.let { sendGapEntry(sink, it) }
    }

    private suspend fun sendGapEntry(sink: SuspendingSink, gapEntry: GapEntry): SinkError? {
        val call = SinkCall(batch = null, SinkCall.Step.SEND, owner.callClock.load())
        if (!beginCall(call)) return null
        val error = send(sink, listOf(gapEntry.entry), gapEntry = gapEntry)
        return if (endCall(call)) error.also { gapWrittenAtClose(gapEntry, it) } else null
    }

    /** [gapWritten] for a gap entry in a call of its own before a close, whose failure nothing else reports. */
    private fun gapWrittenAtClose(gapEntry: GapEntry, error: SinkError?) {
        gapWritten(gapEntry, error.about(gapEntry))
        if (error != null) callingSink { if (error is SinkError.Rejected) rejected(error) else failed(error) }
    }

    /**
     * Sends [entries], those of [batch] and [gapEntry] among them, unless a close dropped the batch. Returns once
     * everything the sink started for it has ended too.
     */
    private suspend fun send(
        sink: SuspendingSink,
        entries: List<LogEntry>,
        batch: Batch? = null,
        gapEntry: GapEntry? = null,
    ): SinkError? {
        closedSinceWrite = false
        gapBeingWritten = gapEntry
        isGapAlone = batch == null
        val sender = currentCoroutineContext()[ContinuationInterceptor] as WorkerDispatcher
        // Kept here, as withTimeoutOrNull returns null for a call that ends by itself once the time is over.
        var isSent = false
        var error: SinkError? = null
        val thrown = try {
            val dispatcher = CallingSink(sender)
            withContext(dispatcher) {
                val job = coroutineContext[Job]
                dispatcher.sending.store(job)
                sending.store(job)
                try {
                    withTimeoutOrNull(sink.timeout) {
                        dispatcher.timing.store(coroutineContext[Job])
                        if (batch != null && loseToClose(batch)) return@withTimeoutOrNull
                        error = sink.send(entries, publishedConfig.value).errorOrNull().answerTo(entries)
                        isSent = true
                        batch?.answered(error)
                        owner.stopWorkerAt?.invoke(Logger.Step.SENT)
                    }
                } catch (e: Throwable) {
                    // Its scope ends before it throws. Where a full heap kept it from ending, this scope never ends.
                    if (dispatcher.timing.load()?.isCompleted != true) dispatcher.stopped(coroutineContext)
                    throw e
                }
            }
            null
        } catch (e: Throwable) {
            // A CancellationException too: only a worker that lost its place is cancelled, so it is the sink's own.
            e
        }
        worker.requirePlace(sender.bed)
        sending.store(null)
        gapBeingWritten = null
        if (batch?.isLostToClose == true) return null
        if (thrown != null) return callingSink { threw(thrown) }
        return if (isSent) error else SinkError.Dropped(SendTimedOut(sink.timeout))
    }

    /**
     * [worker] with [callingSink] around each piece it runs of a call that suspends. In between, other code runs on
     * the thread, whose log calls this sink must still get.
     */
    private inner class CallingSink(worker: WorkerDispatcher) : SendDispatcher(worker) {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            val piece = try {
                owner.failAt?.invoke(Logger.Step.RESUMING)
                Runnable { callingSink { block.run() } }
            } catch (e: Throwable) {
                worker.dispatchFailed(context)
                throw e
            }
            worker.dispatch(context, piece)
        }
    }

    /**
     * Runs [block], which calls the sink, with this sink as the thread's current writer. A flush or close from inside
     * one sink's call may lead to a call into another, so each keeps the sinks it was called from: [callers], and on
     * JS and Wasm those further up this thread.
     */
    private inline fun <T> callingSink(callers: Set<InstalledSink> = emptySet(), block: () -> T): T {
        val previous = currentWriter
        val calledFromBefore = calledFrom
        if (previous !== this) calledFrom = if (previous == null) callers else callers + previous + previous.calledFrom
        currentWriter = this
        try {
            return block()
        } finally {
            currentWriter = previous
            calledFrom = calledFromBefore
        }
    }

    private fun writeGapEntry(gapEntry: GapEntry): SinkError? =
        writing(listOf(gapEntry.entry), gapEntry, isGapAlone = true) {
            sink.write(gapEntry.entry, publishedConfig.value)
        }

    private inline fun writing(
        entries: List<LogEntry>,
        gapEntry: GapEntry? = null,
        isGapAlone: Boolean = false,
        write: () -> EmptyResult<SinkError>,
    ): SinkError? {
        closedSinceWrite = false
        gapBeingWritten = gapEntry
        this.isGapAlone = isGapAlone
        return try {
            write().errorOrNull().answerTo(entries)
        } catch (e: Throwable) {
            // A CancellationException included: write does not suspend, so it is the sink's own.
            threw(e)
        } finally {
            gapBeingWritten = null
        }
    }

    private fun writeBatch(sink: BatchSink, entries: List<LogEntry>, gapEntry: GapEntry?): SinkError? {
        val all = if (gapEntry == null) entries else listOf(gapEntry.entry) + entries
        return writing(all, gapEntry) { sink.writeBatch(all, publishedConfig.value) }
    }

    /** Reports the throw with its stack trace; [failed] then finds the name reported and adds no second line. */
    private fun threw(thrown: Throwable): SinkError {
        val error = SinkError.Dropped(Thrown(thrown))
        owner.reportFirstFailure(this, error, thrown) { "sink \"$name\" threw" }
        return error
    }

    /** Moves what a full queue dropped into the pending gap and [SinkHealth.dropped]. */
    private fun foldOverflow() {
        foldFailed()
        // Whole under the lock: a reader finding the count already taken waits until health shows it.
        lock.withLock {
            val before = gap
            val grown = queue.takeDropped(before)
            if (grown != null) {
                val atEnd = queue.takenAtEnd
                gap = grown
                fullNotInHealth += grown.count - (before?.count ?: 0) - atEnd
                endedNotInHealth += atEnd
            }
            if (!isHealthBehind) return
            afterOverflowTaken()
            showDropped()
        }
        val _ = owner.stillDropping(name)
    }

    /** Guarded by [lock]: adds to health what it does not show yet. Where that fails, the next fold does. */
    private fun showDropped() {
        owner.failAt?.invoke(Logger.Step.FOLDING)
        val full = fullNotInHealth.load()
        val ended = endedNotInHealth.load()
        val calls = callsNotInHealth.load()
        publishedHealth.update {
            it.losing(full, DropCause.QUEUE_FULL).losing(ended, DropCause.CLOSED).losing(calls, DropCause.OTHER)
        }
        fullNotInHealth.store(0)
        endedNotInHealth.store(0)
        callsNotInHealth.store(0)
    }

    /** [foldOverflow] for a caller of the app's, which must not get what fails here: the next one then moves it. */
    private fun foldForCaller() {
        try {
            foldOverflow()
        } catch (_: Throwable) {
            owner.isMendDue = true
        }
    }

    /** Takes the pending gap, what a full queue dropped included, leaving none. */
    private fun takeGap(): Gap? {
        foldOverflow()
        return lock.withLock { gap.also { gap = null } }
    }

    /** Counts and reports a failed call. Runs inside that call, as printing [error] is code of the app's. */
    private fun failed(error: SinkError, isWrite: Boolean = false) {
        countFailure(error)
        // After health, which a flush that sees this reads the error from.
        if (isWrite) newestFailedWrite.store(writesBegun.load())
        signalProgress()
        owner.reportFirstFailure(this, error, thrown = null) { "sink \"$name\" failed: ${printed(error)}" }
    }

    /**
     * [failed] for a call the sink rejected. No flush gives up for it, as nothing waits behind it, and standard error
     * hears of it as seldom as of a drop: a sink that writes the entries in between would have each one reported as
     * its first.
     */
    private fun rejected(error: SinkError.Rejected) {
        hasRejected = true
        countFailure(error)
        owner.reportFirstRejection(name, error) { "sink \"$name\" rejects entries: ${printed(error)}" }
    }

    private fun countFailure(error: SinkError) {
        owner.failAt?.invoke(Logger.Step.FAILED)
        publishedHealth.update {
            it.copy(
                failures = it.failures + 1,
                failingSince = it.failingSince ?: now(),
                lastError = error,
            )
        }
    }

    private fun printed(error: SinkError): String = try {
        "$error"
    } catch (e: Throwable) {
        "<error threw ${e.className}>"
    }

    private fun loseAll(batch: Batch, cause: DropCause, byClose: Boolean = false) =
        lose(batch, batch.entries.load(), cause, byClose)

    /**
     * Counts [lost], entries of [batch], as dropped, as [countDropped] does, and settles the batch. A close that gave up
     * during its write may have reported it as pending already.
     */
    private fun lose(
        batch: Batch,
        lost: List<LogEntry>,
        cause: DropCause,
        byClose: Boolean,
    ) {
        // Settled in the step that counts it, so a close reading both never counts a drop as dropped and as pending.
        lock.withLock {
            countDropped(lost, cause, byClose, isReported = byClose && reportedAbandons > batch.abandonsBefore)
            settle(batch)
        }
        if (byClose) afterCloseDropCounted()
    }

    /**
     * Guarded by [lock]: counts [entries] as dropped; [byClose] when a close gave up on them, which reports them as
     * pending, and every later close as lost. The next flush reports them unless that close returned its result, or,
     * with [isReported], has done so already.
     */
    private fun countDropped(
        entries: List<LogEntry>,
        cause: DropCause,
        byClose: Boolean,
        isReported: Boolean = false,
    ) {
        if (entries.isEmpty()) return
        owner.failAt?.invoke(Logger.Step.COUNTING)
        // What may fail for want of memory comes first, so counting again after that counts nothing twice.
        val grown = entries.fold(gap) { gap, entry -> gap.plus(entry) }
        publishedHealth.update { it.losing(entries.size.toLong(), cause) }
        gap = grown
        if (byClose) droppedByClose += entries.size else lostSinceAdded += entries.size.toLong()
        if (!isReported) lostSinceReport += entries.size.toLong()
    }

    private fun countLost(count: Long) {
        lostSinceReport += count
        lostSinceAdded += count
    }

    /**
     * Guarded by [lock]: ends what the worker took last, whose sink is called no more for it. Returns how many entries
     * are lost by it.
     */
    private fun settleOrLose(cause: DropCause): Int {
        val batch = queue.unsettledBatch ?: return 0
        val lost = batch.notTaken()
        lose(batch, lost, cause, byClose = false)
        return lost.size
    }

    private fun settle(batch: Batch) {
        queue.settle(batch)
        signalProgress()
    }

    /** Lets every waiting flush and close look again at what is settled and what failed. */
    private fun signalProgress() {
        if (waiters.load() > 0) progress.update { it + 1 }
    }

    /**
     * [signalProgress] from a log call, whose stack may be too full to resume a flush: that would then never go on, but
     * a coroutine that does not start costs nobody else. One at a time, as a full queue drops with every log call.
     */
    private fun signalProgressLater() {
        if (waiters.load() == 0 || isSignalling.load()) return
        // First, as a full stack may have no room to take the claim back, and no drop would be signalled again.
        requireStackRoom()
        if (!isSignalling.compareAndSet(expectedValue = false, newValue = true)) return
        try {
            val _ = scope.launchWithRoom {
                try {
                    owner.failAt?.invoke(Logger.Step.SIGNALLING)
                    // Without a pause the next would start at once, and keep several cores busy while a flush waits.
                    delay(SIGNAL_PAUSE)
                } finally {
                    // Cleared first, so what is dropped from here on starts the next one.
                    isSignalling.store(false)
                    signalProgress()
                }
            }
        } catch (e: Throwable) {
            isSignalling.store(false)
            throw e
        }
    }

    /** Asks the worker to close the sink after the call it is in; answered at once when it calls the sink no more. */
    private fun requestClose(
        once: Boolean,
        callers: List<InstalledSink>,
        deadline: TimeMark,
    ): CloseRequest {
        val request = lock.withLock {
            val final = finalOutcome
            if (final != null) return CloseRequest(once, emptySet(), deadline).also { it.outcome.value = final }
            // Nothing was written since that close began, and a sink whose own close leads to this one, on whatever
            // thread, would otherwise be closed forever.
            runningClose?.let { return it }
            // Shared, so closes that come while the sink hangs do not pile up.
            val pending = closeRequest.load()
                ?: CloseRequest(once, emptySet(), deadline).also { closeRequest.store(it) }
            pending.once = pending.once && once
            pending.callers += callers
            if (pending.deadline.isBefore(deadline)) pending.deadline = deadline
            pending
        }
        hurry()
        return request
    }

    /** [closeIfRequested] on the worker, which first sends the pending warning of a sink that suspends. */
    private suspend fun closeAsAsked() {
        val deadline = lock.withLock { closeRequest.load()?.deadline }
        owner.failAt?.invoke(Logger.Step.LOOKED)
        // One asked for since then waits for the next round, so none is made without that warning.
        if (deadline == null) return
        warnUntil = deadline
        closeIfRequested(gapFailure = if (suspending == null) null else sendGap(suspending))
    }

    /** Makes the close asked for, if any. For [gapFailure] see [closeSink]. */
    private fun closeIfRequested(gapFailure: SinkError? = null) {
        if (closeRequest.load() == null) return
        val request = lock.withLock { takeCloseRequest().also { runningClose = it } } ?: return
        val outcome = try {
            callClose(request.once, request.callers, gapFailure)
        } catch (e: Throwable) {
            endBrokenClose(request, e)
            throw e
        }
        endRunning(request)
        request.outcome.value = outcome
        afterCloseAnswered()
    }

    /**
     * Says that the worker is no longer in the close asked for by [request]. To call before the answer: whoever gets it
     * may ask again at once, and must not be given this same close. A worker that was replaced changes nothing here.
     */
    private fun endRunning(request: CloseRequest) {
        lock.withLock { if (runningClose === request) runningClose = null }
    }

    /** Answers [request], whose close [thrown] ended halfway, so that nobody waits for it and the next is made. */
    private fun endBrokenClose(request: CloseRequest, thrown: Throwable) {
        // Made first: where the memory has no room for it, the next round finds this close still running.
        owner.failAt?.invoke(Logger.Step.ANSWERING)
        val outcome = CloseOutcome.Closed(Err(SinkError.Dropped(Thrown(thrown))))
        endRunning(request)
        request.outcome.value = outcome
    }

    /** Takes the close asked for, which nobody then changes or joins any more. */
    private fun takeCloseRequest(): CloseRequest? = lock.withLock { closeRequest.exchange(null) }

    /** Answers every close asked for, now and later, with [outcome], once this handle closes the sink no more. */
    private fun endCloseRequests(outcome: CloseOutcome) {
        lock.withLock { if (finalOutcome == null) finalOutcome = outcome }
        takeCloseRequest()?.let { it.outcome.value = finalOutcome }
    }

    /**
     * Writes a pending gap, then closes the sink; with [once], only if something was written since its last close.
     * Entries the close itself lost get their gap written after it, and the sink is closed again. A failed close is a
     * failure of the sink like a failed write. The result also says why a gap could not be written, for a sink that
     * suspends with [sentGapFailure] from before this, unless the sink rejected it.
     */
    private fun closeSink(
        once: Boolean,
        callers: Set<InstalledSink>,
        call: SinkCall,
        sentGapFailure: SinkError?,
    ): EmptyResult<SinkError> {
        if (once && closedSinceWrite) return lastClose
        val closed = callingSink(callers) {
            val gapFailure = sentGapFailure ?: writeGap(call)
            val closeFailure = closeSinkOnce(call)
            foldOverflow()
            // What a suspending sink lost meanwhile waits for its next batch or close, as this cannot suspend.
            val lostWhileClosing = suspending == null && gapFailure == null && lock.withLock { gap != null }
            val lateGapFailure = if (lostWhileClosing) writeGap(call) else null
            val recloseFailure = if (lostWhileClosing && lateGapFailure == null) closeSinkOnce(call) else null
            val ownFailure = closeFailure ?: recloseFailure
            if (ownFailure != null) failed(ownFailure)
            val failure = ownFailure ?: (gapFailure ?: lateGapFailure)?.takeUnless { it is SinkError.Rejected }
            if (failure == null) Ok(Unit) else Err(failure)
        }
        closedSinceWrite = true
        lastClose = closed
        return closed
    }

    private fun closeSinkOnce(call: SinkCall): SinkError? {
        // An abandoned sink is closed all the same.
        val _ = goOnWith(call, SinkCall.Step.CLOSE)
        return closeSinkOnce()
    }

    private fun closeSinkOnce(): SinkError? = try {
        sink.close().errorOrNull()
    } catch (e: Throwable) {
        threw(e)
    }

    /** Writes the gap entry that failed before, then the pending gap, if any; returns why that failed, or null. */
    private fun writeGap(call: SinkCall): SinkError? {
        // Sent before the close began, as this cannot suspend.
        if (suspending != null) return null
        takeFailedGapEntry()?.let { failed ->
            val _ = goOnWith(call, SinkCall.Step.WRITE)
            val error = writeGapEntry(failed)
            gapWrittenAtClose(failed, error)
            if (error != null) return error
        }
        val pending = takeGapEntry() ?: return null
        val _ = goOnWith(call, SinkCall.Step.WRITE)
        return writeGapEntry(pending).also { gapWrittenAtClose(pending, it) }
    }

    private fun takeFailedGapEntry(): GapEntry? = lock.withLock { failedGapEntry.also { failedGapEntry = null } }

    /** An entry for the pending gap, which is then no longer pending; null when nothing was dropped. */
    private fun takeGapEntry(): GapEntry? = takeGap()?.let(::gapEntryOf)

    /** The entry about [pending], or null when it cannot be made: it then waits for the next, and holds up no other. */
    private fun gapEntryOf(pending: Gap): GapEntry? = try {
        owner.failAt?.invoke(Logger.Step.WARNING)
        GapEntry(pending, gapEntry(pending))
    } catch (_: Throwable) {
        lock.withLock { gap = pending.plus(gap) }
        null
    }

    /** The gap entry whose write failed before, or else one for the pending gap, at most one a [GAP_INTERVAL]. */
    private fun takeGapEntryIfDue(): GapEntry? {
        val isDue = lastGapSettled?.let { it.elapsedNow() >= GAP_INTERVAL } != false
        if (isDue && hasUnfolded) foldOverflow()
        val pending = lock.withLock {
            failedGapEntry?.let { failed ->
                failedGapEntry = null
                return failed
            }
            if (!isDue) return null
            gap.also { gap = null }
        }
        return pending?.let(::gapEntryOf)
    }

    /**
     * Notes that [written] went in, or with an [error] keeps it to be written again. Of a rejected one only the count
     * is kept, for a later gap entry.
     */
    private fun gapWritten(written: GapEntry, error: SinkError?) {
        when (error) {
            null -> lastGapSettled = TimeSource.Monotonic.markNow()
            is SinkError.Rejected -> {
                hasRejected = true
                lock.withLock { gap = written.gap.plus(gap) }
                lastGapSettled = TimeSource.Monotonic.markNow()
                giveUpInSink(listOf(written.entry))
            }
            else -> lock.withLock { failedGapEntry = written }
        }
    }

    /**
     * What a flush or close waits for on one sink: [target] settled, unless a write that began after [writesBegun]
     * fails.
     */
    internal class Wait(
        val sink: InstalledSink,
        val target: Long,
        val writesBegun: Long,
        /** How many entries closes had dropped as this began. */
        val closeDrops: Long,
    ) {
        /** Set as this close gives up on the queue. Guarded by the sink's lock, as is [isCutOff]. */
        var giveUp: GiveUp? = null

        /** Whether the caller returned its result while the close still ran. */
        var isCutOff: Boolean = false

        val isOver: Boolean
            get() = sink.isSettled(target)
    }

    /**
     * The [abandon]th time a close gave up on the queue, whose newest entry then was at [target], after closes had
     * dropped [dropsBefore] entries.
     */
    internal class GiveUp(val target: Long, val abandon: Long, val dropsBefore: Long)

    internal companion object {
        /**
         * The sink whose write or close the calling thread is in, and those whose own calls led to that one: a flush
         * or close must not wait for one of them, nor call it.
         */
        fun sinksCallingHere(): List<InstalledSink> = currentWriter?.let { listOf(it) + it.calledFrom }.orEmpty()
    }
}
