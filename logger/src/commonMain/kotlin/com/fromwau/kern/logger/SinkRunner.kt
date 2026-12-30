@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.isError
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmField
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/** How long a worker may take to wake. One that is only late is replaced as well, with no harm but a new coroutine. */
// Worked out at each use, as a full heap can break an initializer for good.
private inline val OVERDUE: Duration get() = 1.seconds

/**
 * Runs one sink: queues what is logged to it and has a worker of its own write that, retry it, close the sink and, once
 * it is removed, end. [next] decides what happens next, [SinkBooks] keeps the state and [SinkCalls] makes the calls.
 *
 * No function here throws. A [flush] or [close] must not be asked for from inside a call into a sink, which would wait
 * for itself: the caller looks at the mark that [SinkHost.stepping] and [SinkHost.inside] set.
 *
 * @param batch the most entries of one write.
 * @param gather how long entries wait for more to be written with them.
 * @param scope what the worker runs in, for as long as the program does. Its handler gets what a worker died of.
 * @param dispatchers makes a dispatcher that runs one task at a time and may be blocked: one is the worker's, and each
 *   deadline and each caller that waits has its own, as a sink that hangs blocks the worker's.
 */
internal class SinkRunner(
    configured: ConfiguredSink,
    name: String,
    onFailure: SinkFailure,
    capacity: Int,
    drop: DropPolicy,
    batch: Int,
    gather: Duration,
    private val host: SinkHost,
    private val scope: CoroutineScope,
    private val dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
) {
    /** One number: how many entries this had no room to queue. Those that did not get here are in [NoRoomCounts]. */
    val noRoom = IntArray(1)

    private val queue = EntryQueue(capacity, drop)
    private val books = SinkBooks(
        queue,
        onFailure,
        batch,
        tellsGivenUp = configured.sink is BatchSink,
        sends = configured.sink is SuspendingSink,
        gather,
        host,
        NoRoomOfSink(noRoom),
    )

    // Made ahead, as a log call says so of a full queue again and again, mostly for a report already made.
    private val queueFull =
        LossReport(LoggerReport.Loss.QueueFull(capacity), "drops entries: its queue of $capacity is full")
    private val waiter = Waiter(dispatchers)
    private val calls = SinkCalls(configured, name, batch, books, host)

    // The worker started last, awake or asleep; null before the first. Whoever changes this first goes on: a worker
    // that wakes, or the call that finds it ended or its wake lost and puts another in its place.
    private val place = AtomicReference<Place?>(null)

    // Whether the stack or heap was too full to wake the worker, which may then sleep for good: a dispatch that ends
    // halfway is lost. A plain field, as whoever finds that has no room for a call.
    @Volatile
    private var isWakeLost = false

    // Whether the deadline in force may lack a watch, without which a sink that hangs is never given up on.
    @Volatile
    private var isWatchOwed = false

    // When the removal is over that the state could not be told of; null for none.
    @Volatile
    private var owedRemoval: ComparableTimeMark? = null

    // Whether the books may have something to tell of that no task could be started for.
    @Volatile
    private var isNewsOwed = false

    /**
     * Whether a step is under way, a suspended send included: from before it asks until what came of it is published,
     * which may run code of the app's. A plain field is enough, as only [stepHere] reads it, where there is one thread.
     */
    private var isStepping = false

    /** Whether the sink is in the config, removed and still writing, closed for good or let go of. For outsiders. */
    val state: StateFlow<SinkState>
        get() = books.state

    /** What the sink lost and how it failed. For outsiders, but reading it brings it up to date. */
    val health: StateFlow<SinkHealth>
        get() = books.health

    /** The same for the logger itself, which reads none of its own flows, as for what a flush or close reports. */
    val healthNow: SinkHealth
        get() = books.healthNow

    /** The settings in force. */
    val config: SinkConfig
        get() = calls.configured.load().config

    /** What [state] shows a moment later, for the logger itself. */
    val stateNow: SinkState
        get() = books.stateNow

    /** How many entries wait, those being written included. */
    val queued: Int
        get() = queue.size

    /** How many log calls stand still now, each until its entry has a place in the full queue or its time is over. */
    val waitingCalls: Int
        get() = queue.waitingCalls

    /** Whether a flush or a close has no answer yet, or a removal or a close has a deadline that still counts. */
    val isWaitedFor: Boolean
        get() = books.isWaitedFor

    /** How long the call into the sink that runs now has taken, its transform and warning included; null for none. */
    val busyFor: Duration?
        get() = books.busyFor

    /** Whether the sink was removed and is closed for good or let go of. */
    val isDead: Boolean
        get() = books.isDead

    /** Whether no call into the sink runs any more and none will: only then may another runner have the same sink. */
    val isOver: Boolean
        get() = books.isDead && !(books.isLetGo && hasWorker)

    /** Has the calls from the next one on use the settings and the transform of [configured], for the same sink. */
    fun configure(configured: ConfiguredSink) = calls.configured.store(configured)

    /** Has the sink's losses count what [counts] has for the sink at [place] too, which is to replace [inForce]. */
    fun countIn(counts: NoRoomCounts, place: Int, inForce: NoRoomCounts) = books.countIn(counts, place, inForce)

    /**
     * Queues [entry], or drops one as the sink's [DropPolicy] says when the queue is full, or [entry] itself once the
     * sink was removed. Returns a log call in line for room, for [awaitRoom] or [leaveLine]; null for any other.
     *
     * @param mayWait false for a held entry, offered under the logger's lock, where no code of the app's may run, by a
     *   flush or close. That is to ask this runner next, which tells of what came of the offer.
     */
    fun offer(
        entry: LogEntry,
        behindOwn: Boolean = false,
        mayWait: Boolean = true,
        sent: Sent = Sent(writer = null),
    ): Offered.Waiting? {
        val before = sent.next
        val offered = orWithoutRoom(
            call = { queue.offer(entry, behindOwn, mayWait, sent) },
            failed = {
                // Where next has moved on the queue has the entry, and only the wake is lost.
                if (sent.next == before) noRoom[0] = noRoom[0] + 1 else isWakeLost = true
                return null
            },
        )
        sent.waking = this
        // The entry is in the books, and the next call wakes.
        orWithoutRoom(call = { follow(offered, isReplay = !mayWait) }, failed = { isWakeLost = true })
        sent.waking = null
        return offered as? Offered.Waiting
    }

    /**
     * Says that an [offer] or a wait for room ended while it woke the worker, with no `catch` of its own run, as on a
     * full JVM heap.
     */
    fun wakeBrokeOff() {
        isWakeLost = true
    }

    /** Waits until [caller] has room, or its entry or another is dropped, for at most its whole time since [start]. */
    fun awaitRoom(caller: Offered.Waiting, start: TimeMark, sent: Sent) =
        leavingLine(caller, sent) { queue.awaitRoom(caller, start) }

    /** Has the entry of [caller], whose log call cannot wait, take the place of another one now. */
    fun leaveLine(caller: Offered.Waiting, sent: Sent) = leavingLine(caller, sent) { queue.leaveLine(caller) }

    /**
     * Has all that is queued written at once. The answer comes once it is written or lost, once a write that began
     * after this failed and is to be retried, or at [by]. Null where the stack or the memory is full.
     */
    fun flush(by: TimeSource.Monotonic.ValueTimeMark): Asked<FlushEnd>? = orWithoutRoom(
        call = {
            catchUp()
            val begun = books.flush()
            val _ = follow(begun.todo)
            asked(begun.wait, until = by) { flushHere(begun, by) }
        },
        failed = {
            isWakeLost = true
            isNewsOwed = true
            null
        },
    )

    /**
     * Has all that is queued written and then the sink closed, unless nothing was written since its last close. What is
     * not written at [by] is lost, all but a write that runs then, and the sink closed all the same. The answer comes
     * by then or a [CLOSE_GRACE] later: how the sink closed, or [SinkError.TimedOut] with how many entries were not
     * written in time. A sink that is removed, before this or meanwhile, closes in the time its removal has, and the
     * answer tells of that. Null where the stack or the memory is full.
     */
    fun close(by: TimeSource.Monotonic.ValueTimeMark): Asked<EmptyResult<SinkError>>? = orWithoutRoom(
        call = {
            catchUp()
            val begun = books.close(by)
            val _ = follow(begun.todo)
            asked(begun.wait, until = by + CLOSE_GRACE) { closeHere(begun) }
        },
        failed = {
            isWakeLost = true
            isNewsOwed = true
            // Of no effect where the close was not told of.
            isWatchOwed = true
            null
        },
    )

    /**
     * Takes no entry from now on, writes what is queued and closes the sink for good, all on the worker. At [by] what
     * is left is lost, and the sink let go of where a call into it still runs.
     */
    fun remove(by: TimeSource.Monotonic.ValueTimeMark) {
        val mark: ComparableTimeMark = by
        // Owed only once it failed, as any other thread that catches up would remove it at the same time.
        orWithoutRoom(call = { removeNow(mark) }, failed = { owedRemoval = mark })
        // What is left is owed, as isBehind says.
        orWithoutRoom(call = { catchUp() }, failed = {})
    }

    /** Whether a removal, its watch, the word of it or a wake found no room, for [catchUp] to be called later. */
    val isBehind: Boolean
        get() = owedRemoval != null || isNewsOwed ||
            !books.isDead && (isWakeLost || isWatchOwed || place.load()?.worker?.isStopped != false)

    /** Does what is left of a removal and starts the worker or the watch that could not start before. */
    fun catchUp() {
        orLater { owedRemoval?.let(::removeNow) }
        orLater { if (isNewsOwed) tellLater() }
        // Until the state knows of the removal, there is nothing to watch or for the worker to do.
        if (owedRemoval != null) return
        orLater { if (isWakeLost || place.load() != null) wakeIfStopped() }
        orLater { if (isWatchOwed) watch() }
    }

    /** Runs [step], which the next call tries again where it finds no room. */
    private inline fun orLater(step: () -> Unit) = orWithoutRoom(call = step, failed = {})

    /** Has the state know of the removal. The watch and the wake that follow are owed until [catchUp] has done them. */
    private fun removeNow(by: ComparableTimeMark) {
        books.remove(by)
        // After that, as another thread may do both at once, which is of no use before the state knows.
        isWatchOwed = true
        isWakeLost = true
        isNewsOwed = true
        owedRemoval = null
        tellLater()
    }

    /** Tells of the news in a task, as a collector resumed in place must not hold up or undo a change of the config. */
    private fun tellLater() {
        val telling = scope.launch(dispatchers()) { books.announce() }
        if (!telling.isCancelled) isNewsOwed = false
    }

    /** Counts [count] entries logged between [from] and [to] that the sink took and then lost by itself. */
    fun lostBySink(count: Long, from: Instant, to: Instant) {
        books.lostBySink(count, from, to)
        host.lost(LossReport(LoggerReport.Loss.LostBySink(count), "lost ${entries(count)} it had taken"))
    }

    /** Counts [entry] as lost to [error] though its write went well, as Node.js tells of a line later. */
    fun lostAfterWrite(entry: LogEntry, error: SinkError) {
        books.lostAfterWrite(entry, error)
        host.lost(LossReport(LoggerReport.Loss.NotWritten(error), "lost lines it had taken: ${printed(error)}"))
    }

    /** Reports what [source] threw for this sink, unless it threw one of that class before, for the same [key]. */
    fun threw(source: ThrowSource, message: String, thrown: Throwable, key: String = "") =
        calls.threw(source, message, thrown, key)

    private inline fun leavingLine(caller: Offered.Waiting, sent: Sent, leave: () -> Offered.Outcome?) {
        // Where it breaks off, out of line now, so that no later entry of its thread passes it.
        val outcome = orWithoutRoom(call = leave, failed = { leaveLineOrNull(caller) })
        if (outcome == null) {
            if (caller.isLost) noRoom[0]++
            return
        }
        // As in offer.
        sent.waking = this
        orWithoutRoom(call = { follow(outcome) }, failed = { isWakeLost = true })
        sent.waking = null
    }

    /** Null also where there is no room: it is still in line then, and gets its place as soon as there is. */
    private fun leaveLineOrNull(caller: Offered.Waiting): Offered.Outcome? =
        orWithoutRoom(call = { queue.leaveLine(caller) }, failed = { null })

    /** Does what became of an entry asks for. */
    private fun follow(offered: Offered, isReplay: Boolean = false) {
        when (offered) {
            Offered.Outcome.DroppedAtEnd -> Unit
            Offered.Outcome.ForIdleWorker, is Offered.Waiting -> wake(isReplay)
            Offered.Outcome.Queued, Offered.Outcome.Dropped -> wakeIfStopped(isReplay)
            Offered.Outcome.DroppedFirst -> {
                wakeIfStopped(isReplay)
                host.lost(queueFull)
            }
        }
    }

    private fun tell(action: Action): Todo = follow(books.tell(action))

    /** Does what of [todo] is not the worker's, and returns what is. */
    private fun follow(todo: Todo): Todo {
        val left = if (todo is Todo.Watch) todo.then else todo
        // Where it cannot begin it is owed. The worker must wake all the same, and does the most of it alone.
        if (todo is Todo.Watch) {
            // Here, as there may be no room to begin that call at all.
            isWatchOwed = true
            orLater { watch() }
        }
        if (left == Todo.WakeWorker) wake()
        return left
    }

    /** Has the state give up at the deadline in force, unless what it is to give up on is over before. */
    private fun watch() {
        // Before the deadline is read, so that the watch of one set from here on is owed again.
        isWatchOwed = false
        orWithoutRoom(
            call = {
                val mark = books.deadline ?: return
                val wait = books.watch(mark)
                if (wait.over.isCompleted) return
                val watching = scope.launch(dispatchers()) {
                    waitInTask(wait.over, mark)
                    books.end(wait)
                    if (!wait.over.isCompleted) {
                        val _ = tell(Action.DeadlinePassed)
                    }
                }
                if (watching.isCancelled) isWatchOwed = true
            },
            failed = { thrown ->
                isWatchOwed = true
                throw thrown
            },
        )
    }

    // The worker.

    /** A coroutine that makes the calls into the sink, and what wakes it. */
    private inner class Worker {
        private val wakes = Mailbox<Unit>()

        /** In [place] from before it is started and while it sleeps. It may be replaced then, being in no call. */
        val asleep = Place(this, isAsleep = true)
        val awake = Place(this, isAsleep = false)

        // When it was first asked to wake from this sleep; null before that.
        @Volatile
        private var askedAt: TimeMark? = null

        // Whether the coroutine library failed to run it on, as on a full heap, which its job may never hear of.
        @Volatile
        private var isBroken = false

        // Whether it ever ran. One whose start was refused is not replaced at once, as the next would be refused too.
        @Volatile
        private var hasRun = false

        /** Whether its code has ended. Its job may never say so, where that waits for a scope that was never made. */
        @Volatile
        @JvmField
        var hasEnded = false

        /**
         * One element: whether nothing resumes it after the piece that runs now, as the library lost what it waits for.
         * Of that piece alone, and an array, as whoever sets it may have no room for a call.
         */
        @JvmField
        val isLost = BooleanArray(1)

        // Lazy, so that of two threads that make one only one starts it. With a parent of its own, as that of all the
        // logger's tasks would keep one that never ends, and its batch, in memory.
        val job: Job = scope.launch(
            SupervisorJob() + Watched(dispatchers()) + noting(scope.coroutineContext[CoroutineExceptionHandler]),
            CoroutineStart.LAZY,
        ) {
            try {
                if (wakeUp()) work(this@Worker)
            } finally {
                hasEnded = true
            }
        }

        /** Whether nothing of it runs any more, or will. It is cancelled only once another has its place. */
        val isStopped: Boolean
            get() = hasEnded || job.isCancelled || isBroken || place.load() === asleep && isOverdue

        /** Whether no other has taken its place. */
        val hasPlace: Boolean
            get() = place.load()?.worker === this

        /** Whether it was asked to wake so long ago that the task for it is lost, as on a heap that was full. */
        private val isOverdue: Boolean
            get() = askedAt?.let { it.elapsedNow() > OVERDUE } == true

        fun wake() {
            if (askedAt == null) askedAt = TimeSource.Monotonic.markNow()
            // One whose starter failed right before; any other goes on as it is.
            val _ = job.start()
            wakes.put(Unit)
        }

        /** Sleeps until [wake] or [mark], where there is one. False where another took its place meanwhile. */
        suspend fun sleep(mark: ComparableTimeMark?): Boolean {
            askedAt = null
            place.store(asleep)
            when {
                mark == null -> wakes.take()
                books.isGathering || books.isAwaited -> {
                    val _ = withTimeoutOrNull(-mark.elapsedNow()) { wakes.take() }
                }
                // The backoff of a sink that fails for ever must not keep a program on Node running.
                else -> withinLimit(-mark.elapsedNow()) { wakes.take() }
            }
            return wakeUp()
        }

        /** Ends the wait it may still be in, which could keep a program on Node running, once another has its place. */
        fun end() {
            // Where there is no room, it ends as it wakes.
            orWithoutRoom(call = { job.cancel() }, failed = {})
        }

        /** Has another take its place now if there is room for one, or else from the next call on. */
        private fun broke() {
            isBroken = true
            if (hasRun) catchUp()
        }

        private fun wakeUp(): Boolean {
            hasRun = true
            return place.compareAndSet(asleep, awake)
        }

        private fun noting(next: CoroutineExceptionHandler?) = CoroutineExceptionHandler { context, thrown ->
            // What a handler of the sink's throws comes here too, in an Exception, and the coroutine goes on.
            if ((thrown is Error || job.isCancelled) && isOwn(context)) broke()
            // Told once, as every log call tries again where no thread can be had.
            if (hasRun || !books.isStartFailing) next?.handleException(context, thrown)
        }

        /** Whether [context] is of this coroutine, and not of one that the sink started in a send. */
        private fun isOwn(context: CoroutineContext): Boolean = when (val runsOn = context[ContinuationInterceptor]) {
            is Watched -> true
            is InsideSink -> runsOn.isAround(context[Job])
            else -> false
        }

        private inner class Watched(private val behind: CoroutineDispatcher) : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                val beginning = (context[ContinuationInterceptor] as? InsideSink)?.takeIf { it.around == null }
                try {
                    behind.dispatch(context, Piece(context, block))
                } catch (e: Throwable) {
                    if (beginning == null) {
                        if (isOwn(context)) isBroken = true
                        throw e
                    }
                    // In this order, as the send sets around before it looks at the refusal: either it stops, or this
                    // sees that it runs. Refused, it throws into the worker, which goes on.
                    beginning.refusal = e
                    if (beginning.around == null) throw e
                    beginning.refusal = null
                }
            }
        }

        private inner class Piece(private val context: CoroutineContext, private val block: Runnable) : WatchedTask {
            override fun run() {
                try {
                    block.run()
                } catch (_: Throwable) {
                    // The library's own failure, as what the coroutine throws ends its job. Thrown on, it would end an
                    // app on Android.
                    died()
                }
                // Only now, as a send that fails to begin may as well return, and its worker goes on.
                if (context[ContinuationInterceptor] is Watched && (isLost[0] || hasEnded)) broke()
            }

            override fun died() {
                if (isOwn(context)) broke()
            }
        }
    }

    private class Place(val worker: Worker, val isAsleep: Boolean)

    // One that is broken counts, as a dispatcher may keep what it refused and run it later.
    private val hasWorker: Boolean
        get() = place.load()?.worker?.let { it.hasEnded || it.job.isCancelled } == false

    private fun wakeIfStopped(isReplay: Boolean = false) {
        if (isWakeLost || place.load()?.worker?.isStopped != false) wake(isReplay)
    }

    /** @param isReplay whether this runs under the logger's lock, as [offer] may. */
    private fun wake(isReplay: Boolean = false) {
        val wasLost = isWakeLost
        // First, so that a wake lost from here on is seen.
        isWakeLost = false
        orWithoutRoom(
            call = {
                startWorker(wasLost, isReplay)
                val placed = place.load()
                if (placed != null) placed.worker.wake()
            },
            failed = { thrown ->
                isWakeLost = true
                throw thrown
            },
        )
    }

    /** Starts a worker where there is none, or where one sleeps whose wake [isLost]. */
    private fun startWorker(isLost: Boolean, isReplay: Boolean) {
        val last = place.load()
        val goesOn = last != null && !last.worker.isStopped && !(isLost && last.isAsleep)
        if (goesOn || books.isDead) return
        if (isReplay && last != null) {
            // The end of the last one runs code of the app's, so this is for the flush or close that follows.
            isWakeLost = true
            return
        }
        val next = Worker()
        if (!place.compareAndSet(last, next.asleep)) return next.job.cancel()
        try {
            val _ = next.job.start()
        } catch (e: Throwable) {
            next.job.cancel()
            books.startFailed(e)
            // The flush or close that follows a replay tells of it.
            if (!isReplay) books.tellHealth()
        }
        last?.worker?.end()
    }

    private suspend fun work(worker: Worker) {
        // By this worker and before it asks: any other thread could end a call this one has begun meanwhile.
        var todo = stepping { endBrokenCall().also { books.started() } }
        while (worker.hasPlace) {
            stepping { calls.tellGivenUp() }
            todo = when (val now = todo) {
                is Todo.Write -> {
                    var hasFailed = false
                    now.call.isMade[0] = true
                    val next = stepping {
                        val report = calls.writeOrSend(now.call, worker.isLost)
                        hasFailed = report is Action.Returned && report.result.isError()
                        tell(report)
                    }
                    // A retry without a pause would otherwise leave JS no turn for anything else.
                    if (hasFailed) yield()
                    next
                }
                is Todo.Close -> stepping { tell(calls.closeOrSend(now.call, worker.isLost)) }
                Todo.Sleep -> if (worker.sleep(mark = null)) Todo.Ask else return
                is Todo.SleepUntil -> if (worker.sleep(now.mark)) Todo.Ask else return
                Todo.CloseAndEnd -> return stepping { calls.closeLetGo() }
                Todo.End -> return
                Todo.Ask, Todo.Done, Todo.WakeWorker, Todo.Take, is Todo.Watch, is Todo.Lose, is Todo.LoseQueued ->
                    stepping { tell(Action.Ask) }
            }
        }
    }

    private inline fun <T> stepping(step: () -> T): T {
        isStepping = true
        try {
            return step()
        } finally {
            isStepping = false
        }
    }

    /** Ends the call that the last worker died in, if it did, and returns what is left to do. */
    private fun endBrokenCall(): Todo = books.endBrokenCall(
        failed = { error, thrown -> host.inside { host.failed(error, thrown) } },
        error = { SinkError.Dropped(Thrown(IllegalStateException("the sink's worker stopped during the call"))) },
    )

    // A flush or close on the calling thread, where no thread can wait.

    /**
     * Makes the next call into the sink here and returns its report; null where there is none to make now, or where
     * this is asked for from inside another step, whose call is still running. Throws where the stack is too full for a
     * call, before it begins one.
     */
    private fun stepHere(): Action? {
        if (isStepping) return null
        requireStackRoom()
        val wasLost = isWakeLost
        // Ahead, as on Wasm a full stack in the sink ends this with no catch: the next call then has a new worker.
        isWakeLost = true
        val report = stepping { stepAlone() }
        isWakeLost = wasLost
        return report
    }

    private fun stepAlone(): Action? {
        // One that a worker died in: the next worker gets no turn before this returns.
        val left = endBrokenCall()
        calls.tellGivenUp()
        val call = callOf(left) ?: callOf(tell(Action.Ask)) ?: return null
        val isMade = call.isMade
        return orWithoutRoom(
            call = {
                val report = when (call) {
                    is Call.Write -> calls.write(call)
                    is Call.Close -> calls.close(call)
                }
                if (tell(report) == Todo.CloseAndEnd) calls.closeLetGo()
                report
            },
            failed = { thrown ->
                // Whoever comes next makes it again, as the sink knows nothing of it.
                if (!isMade[0] && thrown.isNoRoom) throw thrown
                diedHere(call, thrown)
            },
        )
    }

    private fun callOf(todo: Todo): Call? = when (todo) {
        is Todo.Write -> todo.call
        is Todo.Close -> todo.call
        else -> null
    }

    /** Ends [call], which [thrown] ended outside of all that is caught in it, as failed, and returns its report. */
    private fun diedHere(call: Call, thrown: Throwable): Action {
        val cause = call.thrown[0] as? Throwable ?: thrown
        val error = SinkError.Dropped(Thrown(cause))
        if (books.endBrokenCall { error } == Todo.CloseAndEnd) calls.closeLetGo()
        host.inside { host.failed(error, cause) }
        return Action.Returned(call, Err(error), spread = 0.0)
    }

    private fun flushHere(begun: SinkBooks.Begun<FlushEnd>, by: TimeMark): FlushEnd {
        val answer = books.end(begun.wait)
        if (calls.isSuspending) return answer
        return thenWake {
            var hasFailed = false
            while (!books.isSettled(begun.target)) {
                val report = (if (by.hasPassedNow()) null else stepHere()) ?: return books.stillQueued(error = null)
                val isFailedAgain = hasFailed && books.isRetrying
                if (isFailedAgain) return books.stillQueued((report as? Action.Returned)?.result?.errorOrNull())
                hasFailed = books.isRetrying
                if (hasFailed) tryAgainNow()
            }
            FlushEnd.Settled
        }
    }

    private fun closeHere(begun: SinkBooks.Begun<EmptyResult<SinkError>>): EmptyResult<SinkError> {
        if (calls.isSuspending) {
            val end = books.end(begun.wait)
            // Nothing is left to write, and the worker makes a close still due.
            return if (end == Err(SinkError.TimedOut(0))) Ok(Unit) else end
        }
        return thenWake {
            var hasFailed = false
            while (!begun.wait.over.isCompleted) {
                val _ = stepHere() ?: break
                val isFailedAgain = hasFailed && books.isRetrying
                hasFailed = books.isRetrying
                if (isFailedAgain) {
                    val _ = tell(Action.Close(TimeSource.Monotonic.markNow()))
                } else if (hasFailed) {
                    tryAgainNow()
                }
            }
            books.end(begun.wait)
        }
    }

    /**
     * Has the worker look at what the [steps] on the calling thread left. Where one of them broke off, [isWakeLost] has
     * a new worker take over, which first ends the call that one was in.
     */
    private inline fun <T> thenWake(steps: () -> T): T {
        // Now rather than with the next log call, whose entry would come into the pause after the failure.
        afterThisTurn(::endStepLeft)
        try {
            return orWithoutRoom(
                call = steps,
                failed = { thrown ->
                    isWakeLost = true
                    isNewsOwed = true
                    throw thrown
                },
            )
        } finally {
            orWithoutRoom(call = { wake() }, failed = { isWakeLost = true })
        }
    }

    /** Has a new worker end the call that a flush or close on the calling thread died in, if it did. */
    private fun endStepLeft() {
        // Not by isStepping, which may be set back all the same: this one stepHere sets ahead and takes back last.
        if (!isWakeLost) return
        isStepping = false
        catchUp()
    }

    private fun tryAgainNow() {
        val _ = tell(Action.Hurry)
    }

    private fun <T : Any> asked(wait: SinkWait<T>, until: ComparableTimeMark, runHere: () -> T) =
        Asked(wait, until, waiter, runHere, end = { books.end(wait) })
}
