@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.getOrElse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.plusAssign
import kotlin.jvm.JvmField
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** How long a sink must have dropped nothing before its next drop is reported on standard error again. */
private inline val DROP_REPORT_QUIET: Duration get() = 1.minutes

/** How long a log call waits in all for its fields blocks that run on other threads, before it logs without them. */
private inline val FIELDS_WAIT: Duration get() = 100.milliseconds

/** How many entries [Logger.holdUntilConfigured] holds; past that the oldest give way. */
private const val MAX_HELD = 1024

/** Past this many losses of removed sinks not yet reported, those of one name are summed. */
private const val MAX_KEPT_LOSSES = 256

/** In how many waits a retired list's time passes: see [Logger.endLater]. */
private const val LIST_WAITS = 5

/** How many different errors removed sinks of one name failed to close with are kept for the next close. */
private const val MAX_KEPT_ERRORS = 16

/**
 * Sends each entry to the [LogSink]s in its [config]. A log call checks the levels, builds the message and queues the
 * entry for each sink that takes it, then returns. It never suspends, never throws and never waits for a sink to
 * write, unless that sink's [LogSink.drop] is [DropPolicy.Wait]; it may wait briefly for a lock while it queues the
 * entry or during a hold, and up to 100 ms for a [TaggedLogger.fields] block that runs on another thread. Each sink
 * writes on its own worker, so a slow disk or a failing network holds up nothing but that sink.
 *
 * Logging catches what your code throws, so a logger never ends an app and keeps logging up to a crash: a message
 * block, a sink's write or close, a field value's `toString()`, a throwable's message. Each throw is logged with its
 * stack trace, to standard error and to the other sinks: a sink's throw once until it writes again, a value's once per
 * field and kind of throw for each sink. [configure] is setup, and catches nothing.
 *
 * ```kotlin
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(StderrSink(format = LogFormat.JSON))) }
 *     .onError { error -> System.err.println("no JSON log: $error") }
 * Log.tag("Scanner").i("count" to files.size) { "scan complete" }
 * Log.close()   // on the way out: waits for each sink's queue, then closes that sink
 *     .onError { failed -> System.err.println("some logs were not written: ${failed.errors}") }
 * ```
 *
 * A new logger starts with one [PlatformSink], as [Log] does. Use [Log] unless you need a second, independent
 * logger. Safe to call from any thread.
 */
public class Logger {
    init {
        if (!hasMadeLogger) makeRoomForLogger()
        // Loads what parks a thread: a flush after a full heap could not wait with what first loaded on that heap.
        if (hasThreads) {
            val _ = currentParkableThread()
        }
    }

    // Test seams, set right after construction. Kept out of the constructor, which a user's mistyped call lists.
    internal val report = AtomicReference<(String) -> Unit>(::reportToStandardError)

    internal val retireTimeout = AtomicReference(5.seconds)

    /** Times each call into a sink, so a test can have one take long without a machine that stalls counting. */
    internal val callClock = AtomicReference<TimeSource>(TimeSource.Monotonic)

    /** Makes the dispatcher of each sink's worker and stall watch, so a test can give it one that fails. */
    internal var workerDispatcher: () -> CoroutineDispatcher = ::sinkDispatcher

    internal val dropReportQuiet = AtomicReference(DROP_REPORT_QUIET)

    internal val fieldsWait = AtomicReference(FIELDS_WAIT)

    /** Runs in a log call that found a run of its fields block under way, before it waits for that run. */
    internal var beforeFieldsWait: (() -> Unit)? = null

    /** Runs at each [Step], so a test can throw there what a full stack or heap would. */
    internal var failAt: ((Step) -> Unit)? = null

    /** Runs in a worker at [Step.TAKEN] and [Step.SENT], so a test can have its coroutine never go on. */
    internal var stopWorkerAt: (suspend (Step) -> Unit)? = null

    internal enum class Step {
        CHECKING,
        BUILDING,
        OFFERING,
        COUNTING,
        QUEUED,
        WAKING,
        WOKEN,
        LEAVING,
        TAKEN,
        SENT,
        WARNING,
        WRITING,
        WROTE,
        WAITING,
        FOLDING,
        FAILED,
        LOOKED,
        FAILING,
        RECOVERING,
        REPORTING,
        MENDING,
        RESUMING,
        REPLACING,
        SIGNALLING,
        WATCHING,
        CLOSING,
        CONFIGURING,
        TAKEN_BACK,
        WATCHED,
        HELD,
        ANSWERING,
    }

    /** Runs in a log call after it joined the list in force, before it offers, so a test can change the list then. */
    internal var beforeOffer: (() -> Unit)? = null

    // Not Dispatchers.Default, whose threads an app can hold: a worker or stall watch waiting for one would keep each
    // removed sink in memory.
    private val scope = CoroutineScope(
        SupervisorJob() +
            sinkDispatcher() +
            TaskFailures { e ->
                reportFailure("a task of the logger failed\n${e.stackTraceOrPlaceholder()}") { text ->
                    LoggerReport.Threw(sink = null, e, text)
                }
            },
    )

    /** How many tasks of the logger have not ended, for a test. */
    internal val openTasks: Int
        get() = scope.coroutineContext.job.children.count()

    /** Ends the waits of this logger. Set by a test only. */
    internal var waiter: Waiter = Waiter()

    private val lock = Lock()
    // Held by configure alone, around the code of the app's it runs, so nothing but another configure waits for that.
    // No code of the app's runs under any other lock, here or in a sink, or that code could block all logging.
    private val configuring = Lock()
    private val publishedConfig = Published(LoggerConfig(emptyList()), scope)
    private val publishedSinks = Published(emptyList<InstalledSink>(), scope)

    // Read by a log call that failed as well, to count its entry.
    private val delivery = AtomicReference(Delivery(emptyList(), emptyList()))

    // Removed sinks whose worker may still be draining, so a config adding one back can take its handle back.
    private val retiring = mutableListOf<InstalledSink>()

    // Abandoned sinks whose call may still be running, so a new handle for the same object waits for it.
    private val stalled = mutableListOf<InstalledSink>()

    // Whether a worker is waiting for lock to prune both lists, which covers every sink done before it gets there.
    private val pruneAsked = AtomicBoolean(false)

    // By name, what removed sinks done draining report: their last close's failure and all they lost, which every
    // close reports. In keptLosses, what they lost since the last flush or close, which the next flush reports.
    private val removedErrors = mutableMapOf<String, List<SinkError>>()
    private val keptLosses = mutableListOf<KeptLoss>()
    private val publishedAbandoned = Published(emptyList<InstalledSink>(), scope)
    private val publishedDraining = Published(emptyList<InstalledSink>(), scope, behind = publishedAbandoned)

    // The names whose failure was reported and that have not written since, and those whose drop or rejected call was
    // reported, with when they last had one. openReports mirrors how many all three hold, so a write with none open
    // takes no lock.
    private val reportLock = Lock()
    private val failingNames = mutableSetOf<String>()
    private val droppingNames = mutableMapOf<String, TimeMark>()
    private val rejectingNames = mutableMapOf<String, TimeMark>()
    internal val openReports = AtomicInt(0)

    // Lists a config change retired that a log call still sends through, or whose count of those calls is off.
    private val endingLists = mutableListOf<Delivery>()

    /**
     * Set when a call failed halfway, as it does when it finds the stack or heap full: it may have left a worker
     * asleep or its list's count off, which the next call mends. A field rather than an atomic, as [FieldsRun.isOver].
     */
    @JvmField
    @Volatile
    internal var isMendDue = false

    private val isHolding = AtomicBoolean(false)
    private val held = ArrayDeque<Held>()
    private var droppedFromThisHold = 0L
    private val publishedHeldDropped = Published(0L, scope)

    /** The sinks the logger sends its entries to, each with the settings in force. Change it with [configure]. */
    public val config: StateFlow<LoggerConfig> = publishedConfig

    /** A handle for each sink in [config], in the same order, which is the order each entry reaches them. */
    public val sinks: StateFlow<List<InstalledSink>> = publishedSinks

    /**
     * The sinks [configure] removed that are still writing what they had queued, their [InstalledSink.state]
     * [SinkState.Draining], oldest removal first. A sink leaves once it is closed or abandoned, or added back.
     *
     * A collector that blocks its thread holds up the other collectors of this flow and those of [abandoned].
     */
    public val draining: StateFlow<List<InstalledSink>> = publishedDraining

    /**
     * The removed sinks [SinkState.Done.Abandoned] in a call that has not returned yet, oldest abandonment first. A
     * sink joins as it leaves [draining], and leaves once that call has returned and its close has run; its state
     * stays Abandoned.
     *
     * A collector that blocks its thread holds up the other collectors of this flow and those of [draining].
     */
    public val abandoned: StateFlow<List<InstalledSink>> = publishedAbandoned

    /** How many entries [holdUntilConfigured] dropped because more than 1024 were held at once. */
    public val heldDropped: StateFlow<Long> = publishedHeldDropped

    init {
        val _ = configure { LoggerConfig() }
        hasMadeLogger = true
    }

    /**
     * Changes the config in one step: the sinks, and the [SinkConfig] each is configured with.
     *
     * ```kotlin
     * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(StderrSink(), SinkConfig(level = LogLevel.DEBUG))) }
     *     .onError { error -> Log.tag("App").w(error) { "no debug output" } }
     * ```
     *
     * Every entry logged before the change goes to the old list's sinks by their old levels, and every entry after it
     * to the new list's sinks by their new ones. On the JVM and Android a removed sink waits five seconds at most for
     * a log call under way: one that stands still for longer, as on a thread that a debugger holds, loses its entry to
     * that sink, which counts it as lost.
     *
     * A sink in both lists, the same object, keeps its [InstalledSink], with its queue and health, and takes the
     * settings its [ConfiguredSink] has now. An added sink starts taking entries. A removed sink takes no further
     * entries, writes what it had queued and is then closed on its own worker; this call does not wait for that.
     * Added back before that close, it takes its [InstalledSink] back, queue and all. A removed sink that keeps
     * failing under [SinkFailure.Retry] gives up after five seconds and counts what it still had as dropped. One whose
     * single write or close runs for five seconds without returning, or longer for a [SuspendingSink] with a longer
     * timeout, is [SinkState.Done.Abandoned]: what it still had, a write still running included, counts as lost, and
     * the logger waits for it no more. [draining] lists the removed sinks not yet done.
     *
     * Unlike logging, configuring catches nothing: a throw from [transform], or from a new sink's [LogSink.name],
     * [LogSink.onFailure], [LogSink.capacity] or [LogSink.drop], read here on your thread, reaches you with nothing
     * changed, and so does a memory or stack found full before the change. Once the new config is in force it no longer
     * throws: what then fails at a sink keeps no other from its turn, and the next log call that a sink takes, [flush]
     * or [close] makes up for it. The list and each [SinkConfig.tags] are copied first, so changing them later changes
     * nothing here.
     *
     * @param transform makes the new config from the current one. It runs once, and one call at a time, so two calls
     *   from different threads never undo each other's change. Only another configure waits for it: until it returns,
     *   logging goes on to the old sinks, and a [flush] or [close] covers those alone. A configure called from inside
     *   it applies at once, and then what the outer one returns replaces it. A throw from this block is not caught.
     * @return [ConfigError.NameTaken] when two sinks in the new list share a name, the same sink listed twice
     *   included, or [ConfigError.Invalid] when a new sink's capacity is below one, its backoff is negative, its
     *   [DropPolicy.Wait] is negative or infinite, or it wraps a [SuspendingSink] with `by`, or when any sink's
     *   [SinkConfig.tags] hold a tag with an empty part, such as `net.`. Nothing changes then. A name may be reused by
     *   a new sink when the change removes the old one. A sink added back while it still drains keeps the name it had,
     *   and shares neither that one nor the one it says now.
     */
    public fun configure(transform: (LoggerConfig) -> LoggerConfig): Result<Unit, ConfigError> = configuring.withLock {
        change(transform(publishedConfig.value))
    }

    /** Makes [next] the config, reading the properties of its new sinks before any lock that others wait for. */
    private fun change(next: LoggerConfig): Result<Unit, ConfigError> {
        // The app may still change its list and the tags in it, also while this reads them.
        val sinks = next.sinks.toList().map { it.copy(config = it.config.withOwnTags()) }
        for ((val sink, val config) in sinks) {
            val unnamed = config.tags.keys.firstOrNull { it.hasEmptyPart() } ?: continue
            val name = publishedSinks.value.firstOrNull { it.sink === sink }?.name ?: sink.name
            return Err(ConfigError.Invalid(name, "a tag needs a name in each part between dots, was \"$unnamed\""))
        }
        val read = mutableListOf<Settings>()
        while (true) {
            val current = publishedSinks.value
            val planned = sinks.map { (val sink) ->
                current.firstOrNull { it.sink === sink }?.let { Kept(it) }
                    ?: read.firstOrNull { it.sink === sink }
                    ?: settingsOf(sink).getOrElse { return Err(it) }.also { read += it }
            }
            // Not so only when a property read just now configured this logger itself, which each sink's do once.
            if (publishedSinks.value === current) return apply(next.copy(sinks = sinks), current, planned)
        }
    }

    private fun apply(
        next: LoggerConfig,
        current: List<InstalledSink>,
        planned: List<Plan>,
    ): Result<Unit, ConfigError.NameTaken> = lock.withLock {
        pruneRetiring()
        pruneStalled()
        requireStackRoom()
        val names = mutableSetOf<String>()
        planned.forEach { plan -> namesOf(plan).forEach { if (!names.add(it)) return Err(ConfigError.NameTaken(it)) } }
        val previous = delivery.load()
        val before = publishedConfig.value
        val installed: List<InstalledSink>
        val added: List<InstalledSink>
        var removed = emptyList<InstalledSink>()
        var following: Delivery? = null
        try {
            installed = planned.mapIndexed { index, plan ->
                when (plan) {
                    is Kept -> plan.installed
                    is Settings -> reclaimed(plan.sink)
                        ?: plan.install(next.sinks[index], this, scope, predecessorOf(plan.sink))
                }
            }
            installed.forEachIndexed { index, sink -> sink.applyConfig(next.sinks[index]) }
            added = installed.filter { it !in current && it !in retiring }
            removed = current.filter { it !in installed }
            following = Delivery(installed, next.sinks.map { it.config })
            following.open()
            failAt?.invoke(Step.CONFIGURING)
            endingLists += previous
            retiring += removed
            val config = publishedConfig.prepare(next)
            val sinks = publishedSinks.prepare(installed)
            failAt?.invoke(Step.CONFIGURING)
            // Nothing below fails, so no log call ever sends through a list that is then undone.
            delivery.store(following)
            publishedConfig.publish(config)
            publishedSinks.publish(sinks)
        } catch (e: Throwable) {
            undo(before, following, removed)
            throw e
        }
        // The new config is in force, so nothing from here on may keep the rest from its turn, or reach the app, which
        // would take it for a config that was refused.
        orMendLater {
            failAt?.invoke(Step.TAKEN_BACK)
            val _ = retiring.removeAll { it in installed }
        }
        added.forEach { orMendLater { it.worker.start() } }
        removed.forEach { orMendLater { it.retire(retireTimeout.load()) } }
        orMendLater {
            previous.retire()
            endRetiredLists()
        }
        orMendLater { publishDraining() }
        orMendLater { forgetReports() }
        if (isMendDue) mend()
        Ok(Unit)
    }

    /**
     * Guarded by [lock]: lets go of the lists that ended, and sees to it that the other retired ones do. A call is in
     * one for a few steps only, but where it [mayEndHalfway] the count of such a list may never get to zero.
     */
    private fun endRetiredLists() {
        val _ = endingLists.removeAll { list ->
            orMendLater { list.endIfRetired() }
            list.hasEnded.load()
        }
        if (!mayEndHalfway) return
        endingLists.forEach { list ->
            // Its watch may have ended halfway too.
            if (list.isRetired && list.watchedUntil.load()?.hasNotPassedNow() != true) orMendLater { endLater(list) }
        }
    }

    /**
     * Ends the retired [list] after [retireTimeout] whatever its count says. That time passes in several waits: where
     * the whole process stood still, as one that was stopped or frozen does, a call still in the list goes on during
     * the next. Without a delay, as a full heap may have ended the one thread that ends every delay, for good.
     */
    private fun endLater(list: Delivery) {
        val timeout = retireTimeout.load()
        val pause = timeout / LIST_WAITS
        // Before the watch begins, which takes it back where it gives up.
        list.watchedUntil.store(TimeSource.Monotonic.markNow() + timeout * 2)
        try {
            val _ = scope.launchWithRoom { watch(list, pause) }
            failAt?.invoke(Step.WATCHED)
        } catch (e: Throwable) {
            list.watchedUntil.store(null)
            throw e
        }
    }

    private suspend fun watch(list: Delivery, pause: Duration) {
        repeat(LIST_WAITS) {
            val end = TimeSource.Monotonic.markNow() + pause
            waiter.awaitEnded(listOf(Job()), end)
            if (list.hasEnded.load()) return
            if (end.hasNotPassedNow()) {
                // No thread could be had to wait on.
                list.watchedUntil.store(null)
                isMendDue = true
                return
            }
        }
        list.isCountOff = true
        list.endIfRetired()
    }

    /**
     * Undoes what a change did before it failed: [before] is still in force, [following] never was, and the sinks to be
     * [removed] stay.
     */
    private fun undo(
        before: LoggerConfig,
        following: Delivery?,
        removed: List<InstalledSink>,
    ) {
        // A sink taken back is still in retiring, where the mend removes it again.
        isMendDue = true
        val _ = retiring.removeAll { it in removed }
        orMendLater {
            following?.let {
                endingLists += it
                it.retire()
            }
        }
        publishedSinks.value.forEachIndexed { index, sink -> orMendLater { sink.applyConfig(before.sinks[index]) } }
        mend()
    }

    /** Runs [step] of what a change or a mend does; where it throws, the next call mends what it left undone. */
    private inline fun orMendLater(step: () -> Unit) {
        try {
            step()
        } catch (_: Throwable) {
            isMendDue = true
        }
    }

    /**
     * The names no other sink of the list may have. A removed sink still draining goes on under its handle's name, or
     * under the one it says now if it is done before the handle is taken back.
     */
    private fun namesOf(plan: Plan): Set<String> = when (plan) {
        is Kept -> setOf(plan.installed.name)
        is Settings -> setOfNotNull(retiring.firstOrNull { it.sink === plan.sink }?.name, plan.name)
    }

    /**
     * The handle of a removed [sink] whose worker may still drain it, so no two workers ever call the sink at once;
     * null once that worker is done with it. It stays in [retiring] until the config that has it is in force, so that
     * a mend removes it again if that fails.
     */
    private fun reclaimed(sink: LogSink): InstalledSink? {
        val installed = retiring.firstOrNull { it.sink === sink } ?: return null
        // A handle closed meanwhile stays listed, so its pending pruneDone keeps what it lost.
        return installed.takeIf { it.reclaim() }
    }

    /** What a new handle for [sink] waits for: the last call into it from the handle before. */
    private fun predecessorOf(sink: LogSink): Job? =
        (retiring.firstOrNull { it.sink === sink } ?: stalled.lastOrNull { it.sink === sink })?.callsReturned

    /**
     * Holds every entry from now on, instead of sending it, until [flush], [awaitFlushed], [close] or [awaitClosed],
     * so an app that logs before it has read its own config lets that config decide what the early entries were
     * worth.
     *
     * ```kotlin
     * Log.holdUntilConfigured()
     * Log.tag("Startup").d { "looking for a config file" }       // held
     * val config = readConfig()
     * Log.configure { current ->
     *     current.copy(sinks = current.sinks.map { it.copy(config = it.config.copy(level = config.logLevel)) })
     * }.onError { error -> Log.tag("Startup").w(error) { "keeping the default level" } }
     * Log.flush()                                                // replayed if DEBUG is on
     *     .onError { error -> System.err.println("startup logs were lost: $error") }
     * ```
     *
     * A held entry builds its message at once, since no level has decided against it yet. The replay sends each
     * entry to every sink configured when the hold ends whose level takes it at that moment, with the time it was
     * logged. At most 1024 entries are held; past that the oldest give way, counted in [heldDropped], and the replay
     * starts with a warning saying how many. Nothing ends a hold by itself, so end it on every path out of your
     * startup.
     */
    public fun holdUntilConfigured() {
        lock.withLock { isHolding.store(true) }
    }

    /**
     * Ends a hold, if any, then waits up to [timeout] for every sink to write what was queued before this call, a sink
     * removed by [configure] and still writing what it had queued included. A sink waiting out a [SinkFailure.Retry]
     * backoff tries again at once; a write that fails under Retry while flush waits ends the wait for that sink, and
     * its entries stay queued for the next retry. A write that fails under [SinkFailure.Drop] loses its entry, which
     * the flush reports as lost, and flush goes on waiting for the rest.
     *
     * Called from inside a sink's write it cannot wait for that sink, which is reported as pending at once. On an
     * interrupted thread it waits as usual, and the thread keeps its interrupt.
     *
     * When the stack is nearly full, it changes nothing: a hold goes on, a sink in its backoff stays there, and it
     * reports at once what is queued or held as [Flushed.StillQueued]. A loss is then left for the next flush to
     * report, with a count of 0 for its name if nothing else is pending there.
     *
     * On JS and Wasm, where a thread cannot wait, it writes the queued entries itself before it returns, until
     * [timeout] has passed. A write that fails under Retry is tried once more at once. It cannot wait for a
     * [SuspendingSink]: it starts that sink's send, and reports what is not sent as it returns as still queued.
     *
     * On Node.js on Linux and macOS, Node may still hold console lines for a pipe when this returns, and a call to
     * `process.exit()` then loses them. This cannot wait for that and counts them as written: call [awaitFlushed]
     * before such an exit, or let `main` return instead.
     *
     * ```kotlin
     * when (val flushed = Log.flush()) {
     *     Ok(Flushed.FullyWritten) -> Unit
     *     is Ok -> println("still queued, nothing lost: $flushed")
     *     is Err -> println("entries were lost: ${flushed.error}")
     * }
     * ```
     *
     * @param idle how long to wait for a sink that takes nothing, so that one that is only slow gets the whole
     *   [timeout] and one that is stuck does not. It starts over with each write the sink answers, by taking or by
     *   rejecting it, and with each entry its [ConfiguredSink.transform] is done with. A write that fails, a backoff
     *   before the next try and an entry a full queue drops do not count, so choose it longer than one write of the
     *   slowest sink takes. Without it there is only [timeout].
     * @return [Flushed.FullyWritten] once every sink wrote everything queued before the call, or
     *   [Flushed.StillQueued] with a [Pending] for each sink name that still holds entries: [Pending.GaveUp] with
     *   the failure of a Retry write, or [Pending.TimedOut] when the time ran out. An error only for a loss:
     *   [FlushError.Lost] with how many entries each name lost since the last flush or close, which this reports
     *   once, and the sinks still holding entries. A sink removed by [configure] adds into the entry of its name.
     */
    public fun flush(timeout: Duration = 5.seconds, idle: Duration = timeout): Result<Flushed, FlushError> {
        if (!hasRoomToWait()) return flushedNothing()
        endHold()
        val limit = WaitLimit(timeout, idle)
        val drain = Drain(waitedOn().draining, InstalledSink.sinksCallingHere())
        val undrained = if (hasThreads) drain.block(scope, limit) else drain.writeHere(limit)
        return flushResult(drain, undrained)
    }

    /**
     * [flush] without blocking a thread, on every platform: ends a hold, if any, and suspends until every sink has
     * written what was queued before this call, for up to [timeout]. The timeout runs in real time, even under
     * `runTest`'s virtual clock.
     *
     * On Node.js it then also waits, within the same [timeout], until Node has written the console lines of these
     * sinks. Those it still holds as the time runs out are reported as [Pending.TimedOut], and may yet be written.
     * Those it could not write, as to a pipe whose reader is gone, are reported as lost.
     *
     * @param idle as in [flush], and for Node.js how long it may write none of those lines.
     * @return what [flush] returns: [Flushed.FullyWritten], [Flushed.StillQueued], or [FlushError.Lost].
     */
    public suspend fun awaitFlushed(
        timeout: Duration = 5.seconds,
        idle: Duration = timeout,
    ): Result<Flushed, FlushError> {
        if (!hasRoomToWait()) return flushedNothing(waitsForNode = true)
        endHold()
        val limit = WaitLimit(timeout, idle)
        val drain = Drain(waitedOn().draining, InstalledSink.sinksCallingHere())
        val undrained = drain.await(scope, waiter, limit)
        return flushResult(drain, undrained, awaitNode(drain.sinks, limit))
    }

    /**
     * Ends a hold, if any, waits up to [timeout] for every sink's queue, a sink removed by [configure] and still
     * draining included, then closes each sink. A write that fails under [SinkFailure.Retry] is tried again after
     * the sink's backoff until it is written or the time runs out; then the entries still queued are dropped,
     * counted in [SinkHealth.dropped], before the sink is closed. On an interrupted thread it waits as usual, and the
     * thread keeps its interrupt. Every sink stays configured and takes the next entry, so call this where your app
     * exits, not to stop logging.
     *
     * It returns by its timeout, or at most a second after it, whatever a sink does in its write or close: each sink
     * is closed on its own worker, all of them side by side, and one that has not finished by then is reported as
     * [SinkError.TimedOut]. A sink that hangs keeps no program alive. Each call closes every sink again, even an idle
     * one, but calls that overlap may share one close of a sink and its result.
     *
     * With no time, such as `close(Duration.ZERO)`, it drops what is queued before it returns and starts no write of
     * it. Only a write already under way goes on, and the warning that says how many a sink dropped may still be
     * written. On JS and Wasm it starts one send of a [SuspendingSink] all the same, unless one is under way.
     *
     * When the stack is nearly full, it changes nothing: a hold goes on, every sink stays open, nothing is dropped, and
     * it reports at once what is queued or held as [SinkError.TimedOut]. What was lost the next close tells. Entries
     * held while no sink is configured are not reported, by [flush] neither.
     *
     * On JS and Wasm, where a thread cannot wait, it writes the queued entries itself before it returns, until
     * [timeout] has passed. A write that fails under Retry is tried once more at once; when that fails too, the entries
     * of that sink still queued are dropped. The sinks' own code runs on your thread there, so a sink's close that
     * never returns cannot be cut off. It cannot wait for a [SuspendingSink]: it starts that sink's send. What
     * is not sent as it returns is reported as [SinkError.TimedOut], still goes out while the program runs, and is
     * dropped once [timeout] has passed. [awaitClosed] waits for it. The same goes for what any sink still has where
     * the stack has room to begin a close but not to write.
     *
     * On Node.js on Linux and macOS, Node may still hold console lines for a pipe when this returns, and a call to
     * `process.exit()` then loses them. This cannot wait for that and counts them as written: end with [awaitClosed],
     * or let `main` return instead of calling `process.exit()`.
     *
     * @param idle how long to wait for a sink that takes nothing, as in [flush]. The sink's own close gets no longer
     *   either.
     * @return `Ok` only when every sink wrote everything queued before the call, never lost an entry since it was
     *   added, and closed cleanly, so this result alone can set an exit status. Otherwise [CloseError] with each
     *   other sink's errors by name. First [SinkError.TimedOut] when the time ran out, or else the error the sink's
     *   own close returned. Then [SinkError.Lost] with every entry lost under that name since it was first added,
     *   including losses a flush already reported and entries an earlier close dropped. A sink removed by
     *   [configure] adds into the entry of its name, where the first 16 errors of such sinks are kept. A flush
     *   after this reports only what is lost from then on.
     */
    public fun close(timeout: Duration = 5.seconds, idle: Duration = timeout): EmptyResult<CloseError> {
        if (!hasRoomToWait()) return closedNothing()
        endHold()
        val waited = waitedOn()
        val closing = closingOf(waited, InstalledSink.sinksCallingHere(), WaitLimit(timeout, idle), isBlocking = true)
        return closeResultOf(closing.block(), waited)
    }

    /**
     * [close] without blocking a thread, on every platform: ends a hold, if any, suspends until every sink's queue
     * has drained, for up to [timeout] of real time, and closes each sink.
     *
     * On Node.js it then also waits, within the same [timeout], until Node has written the console lines of these
     * sinks, so that `process.exit()` loses none after an `Ok`. Those it still holds as the time runs out are reported
     * as [SinkError.TimedOut], and may yet be written. Those it could not write, as to a pipe whose reader is gone, are
     * reported as [SinkError.Lost].
     *
     * In a cancelled coroutine it throws at once, with the close asked for but not waited for. To close in a `finally`,
     * keep it from that:
     *
     * ```kotlin
     * withContext(NonCancellable) { Log.awaitClosed() }
     * ```
     *
     * @param idle as in [close], and for Node.js how long it may write none of those lines.
     * @return `Ok` only when every sink wrote everything, never lost an entry since it was added and closed
     *   cleanly; otherwise [CloseError], as [close] returns it.
     */
    public suspend fun awaitClosed(
        timeout: Duration = 5.seconds,
        idle: Duration = timeout,
    ): EmptyResult<CloseError> {
        if (!hasRoomToWait()) return closedNothing(waitsForNode = true)
        endHold()
        val waited = waitedOn()
        val limit = WaitLimit(timeout, idle)
        val closing = closingOf(waited, InstalledSink.sinksCallingHere(), limit, isBlocking = false)
        val ends = closing.await(waiter)
        return closeResultOf(ends, waited, awaitNode(waited.draining, limit))
    }

    private fun closingOf(
        waited: Waited,
        callingHere: List<InstalledSink>,
        limit: WaitLimit,
        isBlocking: Boolean,
    ) = Closing(waited.draining, callingHere, limit, once = { it in waited.retiring }, isBlocking)

    /**
     * What a close that ended with [ends] returns, with what it found of the sinks removed before it in [waited]. What
     * it reports as lost the next flush does not, so only the thread returning the result calls this. [heldByNode] says
     * how many lines of a sink Node.js still holds, which count as not yet written.
     */
    internal fun closeResultOf(
        ends: List<CloseEnd>,
        waited: Waited? = null,
        heldByNode: Map<InstalledSink, Int> = emptyMap(),
    ): EmptyResult<CloseError> {
        // Under the lock that moves a finished sink's loss into keptLosses, so it is found in one place.
        val errors = lock.withLock {
            keptLosses -= (waited?.keptLosses.orEmpty() + ends.flatMap { it.sink.keptLosses }).toSet()
            ends.map { end ->
                val held = heldByNode[end.sink]?.let(SinkError::TimedOut)
                Named(end.sink.name, listOfNotNull(held) + end.sink.closeErrors(end))
            }
        }
        return closeResult(errors + waited?.removedErrors.orEmpty())
    }

    /** Names the source of the entries you are about to log: `Log.tag("Scanner").i { "done" }`. */
    public fun tag(tag: String): TaggedLogger = TaggedLogger(tag, this)

    /**
     * Logs one entry. Prefer [tag], which reads better at a call site.
     *
     * @param fields structured values; see [TaggedLogger] for how each type is written. The entry keeps a copy of the
     *   map, so you may change it once this returns; the values are kept as they are.
     * @param at the time the entry happened, for one forwarded from elsewhere; null for now.
     * @param message built only when at least one configured sink takes [level], or at once during a hold. A throw
     *   from this block is caught and logged with its stack trace, to standard error and to the sinks; the logger
     *   never throws. The entry is logged with `<message threw ...>` in its place and [throwable] as it was given.
     */
    public fun log(
        tag: String,
        level: LogLevel,
        throwable: Throwable? = null,
        error: ResultError? = null,
        fields: Map<String, Any?> = emptyMap(),
        at: Instant? = null,
        message: () -> String,
    ) {
        logEntry(tag, level, throwable, error, fields, copyFields = true, bound = null, at, message)
    }

    /** [log] with [fields] that nothing changes any more, so the entry takes the map as it is, after [bound]'s. */
    internal fun logWithOwnFields(
        tag: String,
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Map<String, Any?>,
        bound: BoundFields?,
        message: () -> String,
    ) {
        logEntry(tag, level, throwable, error, fields, copyFields = false, bound, at = null, message)
    }

    /** Whether an entry of [tag] at [level] is built: when it is held, or some sink takes it. */
    internal fun takes(
        tag: String,
        level: LogLevel,
    ): Boolean =
        level != LogLevel.OFF && (isHolding.load() || level.severity >= delivery.load().levelsOf(tag).lowest)

    // Apart from the rest, whose size would keep the JVM from inlining this check into a call no sink takes. After a
    // change here run the benchmark filteredCall of :logger-benchmark.
    private fun logEntry(
        tag: String,
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Map<String, Any?>,
        copyFields: Boolean,
        bound: BoundFields?,
        at: Instant?,
        message: () -> String,
    ) {
        if (level == LogLevel.OFF) return
        // In this order, as a hold ends after the config it waited for is in force.
        val isHeld = isHolding.load()
        val current = delivery.load()
        if (!isHeld && level.severity < current.lowest) return
        logOrCount(current, tag, level, throwable, error, fields, copyFields, bound, at, message)
    }

    /** Logs an entry that some sink may take, and counts it as lost for each sink that a failure keeps it from. */
    private fun logOrCount(
        current: Delivery,
        tag: String,
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Map<String, Any?>,
        copyFields: Boolean,
        bound: BoundFields?,
        at: Instant?,
        message: () -> String,
    ) {
        // Every sink's, until it is known.
        var severity = Int.MAX_VALUE
        var checked = current
        var levels: SinkLevels? = null
        var sent: Sent? = null
        var time = at
        try {
            severity = level.severity
            if (!isHolding.load()) {
                checked = delivery.load()
                levels = checked.levelsOf(tag)
                if (severity < levels.lowest) return
                failAt?.invoke(Step.CHECKING)
            }
            time = timeOf(at)
            sent = Sent()
            buildAndSend(tag, level, throwable, error, fields, copyFields, bound, time, sent, message)
        } catch (e: Throwable) {
            // The stack or heap is full, which must not end the app. What is not queued is counted for the sinks of the
            // config in force, unless the call had begun to send to those of another.
            val begun = sent?.list
            val list = begun ?: try {
                delivery.load()
            } catch (_: Throwable) {
                // No room for that call: the config this call found.
                checked
            }
            val known = if (begun != null) sent.levels else if (list === checked) levels else null
            var index = sent?.next ?: 0
            while (index < list.taking.size) {
                if (severity >= list.leastSevereOf(index, tag, known)) list.taking[index].countFailed(time, e)
                index++
            }
        }
    }

    /** [at] or now. Throws while the first entry can load nowhere, before anything of it does. */
    private fun timeOf(at: Instant?): Instant {
        if (!hasLogged) makeRoomForEntry()
        return at ?: now()
    }

    /** Where it throws, [sent] says which sinks have the entry. */
    private fun buildAndSend(
        tag: String,
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Map<String, Any?>,
        copyFields: Boolean,
        bound: BoundFields?,
        time: Instant,
        sent: Sent,
        message: () -> String,
    ) {
        // Sent once the entry is built, so none of your code runs between their places in a queue.
        var reports = emptyList<LogEntry>()
        val text = try {
            message()
        } catch (e: Throwable) {
            reports += entryThrew("message", tag, e)
            keepInterrupt(e)
            "<message threw ${e.className}>"
        }
        val own = try {
            // Copied since another thread may change the map, which can also make the copy throw.
            if (copyFields) fields.toMap() else fields
        } catch (e: Throwable) {
            reports += entryThrew("fields", tag, e)
            keepInterrupt(e)
            fieldsThrew(e)
        }
        val kept = bound?.with(
            own,
            FieldsWait(fieldsWait.load(), beforeFieldsWait),
            onThrow = { e -> reports += entryThrew("fields", tag, e) },
            onSkip = {
                reportFailure(
                    "an entry tagged \"$tag\" lacks the fields of a fields block that another thread was still " +
                        "running after the ${fieldsWait.load()} a call waits for all of its fields blocks. The block " +
                        "is slow, waits for another thread, or needs a lock that a thread holds while it logs. Let " +
                        "it only read values that are at hand. This is told once for each block",
                ) { LoggerReport.FieldsLeftOut(tag, it) }
            },
        ) ?: own

        failAt?.invoke(Step.BUILDING)
        val writer = currentWriter
        var waits: WaitsForRoom? = null
        reports.forEach { waits = holdOrOffer(it, writer, waits) }
        val entry = LogEntry(time, tag, level, text, kept.withTextKeys(), throwable, error)
        waits = holdOrOffer(entry, writer, waits, sent)
        waits?.await()
        // A held entry has not been through the queues yet.
        if (!hasLogged && !isHolding.load()) hasLogged = true
        if (!hasReportedThrow && reports.isNotEmpty()) hasReportedThrow = true
    }

    /**
     * Reports what [message] says for the failing [sink] unless a failure of its name was reported since it last
     * wrote; with [thrown], what it threw, as [reportThrow] does.
     */
    internal fun reportFirstFailure(
        sink: InstalledSink,
        error: SinkError,
        thrown: Throwable?,
        message: () -> String,
    ) {
        val first = reportLock.withLock { failingNames.add(sink.name).also { countOpenReports() } }
        if (!first) return
        if (thrown == null) {
            reportFailure(message()) { LoggerReport.SinkFailed(sink.name, error, it) }
        } else {
            reportThrow(message(), thrown, from = sink, failed = error)
        }
    }

    /**
     * Reports [message] with [thrown]'s stack trace to standard error, and as an error entry carrying [thrown] to
     * every sink but [from], the one that threw; during a hold the entry is held like any other.
     *
     * @param failed the error of the write or close that threw it; null where something else did.
     * @param sink the sink to name in the report.
     */
    internal fun reportThrow(
        message: String,
        thrown: Throwable,
        from: InstalledSink?,
        failed: SinkError? = null,
        sink: InstalledSink? = from,
    ) {
        holdOrOffer(throwReport(message, thrown, sink, failed), from, waits = null)?.await()
    }

    /** [throwReport] for the [part] of an entry that threw [thrown]. */
    private fun entryThrew(part: String, tag: String, thrown: Throwable): LogEntry {
        // Before the text is built, as the JVM can break for good at the first string template too.
        if (!hasReportedThrow) makeRoomForThrow()
        return throwReport("the $part of an entry tagged \"$tag\" threw", thrown)
    }

    /** Reports [message] with [thrown]'s stack trace to standard error, and returns the entry that says so. */
    private fun throwReport(
        message: String,
        thrown: Throwable,
        sink: InstalledSink? = null,
        failed: SinkError? = null,
    ): LogEntry {
        if (!hasReportedThrow) makeRoomForThrow()
        reportFailure("$message\n${thrown.stackTraceOrPlaceholder()}") { text ->
            if (sink != null && failed != null) {
                LoggerReport.SinkFailed(sink.name, failed, text)
            } else {
                LoggerReport.Threw(sink?.name, thrown, text)
            }
        }
        return internalEntry(LogLevel.ERROR, message, throwable = thrown)
    }

    /**
     * Reports the [loss] of a sink called [name] that dropped entries, unless a drop of that name was reported before
     * and it has not recovered since: written an entry after dropping none for [dropReportQuiet]. A sink that drops in
     * bursts so gets one line, not one per burst.
     */
    internal fun reportFirstDrop(name: String, loss: () -> LossReport) {
        if (isFirst(droppingNames, name)) reportLoss(name, loss())
    }

    private fun reportLoss(name: String, lost: LossReport) =
        reportFailure("sink \"$name\" ${lost.says}") { LoggerReport.EntriesLost(name, lost.loss, it) }

    /** [reportFirstDrop] for a call that the sink rejected, which no other drop of that name keeps unsaid. */
    internal fun reportFirstRejection(name: String, error: SinkError.Rejected, message: () -> String) {
        if (isFirst(rejectingNames, name)) reportFailure(message()) { LoggerReport.SinkFailed(name, error, it) }
    }

    /**
     * [reportFirstDrop] without waiting for standard error; returns the job that writes the line, if it writes one.
     * [loss] runs in that job, not on the stack of a log call: on the JVM, a string template that runs for the first
     * time on a full stack fails ever after. Where this throws, the drop counts as not reported.
     */
    internal fun reportFirstDropLater(name: String, loss: () -> LossReport): Job? {
        if (stillDropping(name)) return null
        // First, as a full stack may have no room to take the name back, and no drop of it would be reported again.
        requireStackRoom()
        if (!isFirst(droppingNames, name)) return null
        return try {
            scope.launchWithRoom { reportLoss(name, loss()) }
        } catch (e: Throwable) {
            reportLock.withLock {
                val _ = droppingNames.remove(name)
                countOpenReports()
            }
            throw e
        }
    }

    /** Notes in [reported] that [name] did so just now. Whether it had not since it was last forgotten there. */
    private fun isFirst(reported: MutableMap<String, TimeMark>, name: String): Boolean = reportLock.withLock {
        val first = reported.put(name, TimeSource.Monotonic.markNow()) == null
        countOpenReports()
        first
    }

    /** Says a sink called [name] dropped more entries just now. Whether a drop of that name is reported already. */
    internal fun stillDropping(name: String): Boolean = reportLock.withLock {
        val isReported = name in droppingNames
        if (isReported) droppingNames[name] = TimeSource.Monotonic.markNow()
        isReported
    }

    /** Guarded by [reportLock]. */
    private fun countOpenReports() =
        openReports.store(failingNames.size + droppingNames.size + rejectingNames.size)

    /** Lets the next failure of the sink [name] be reported again, and its next drop once it has dropped none long. */
    internal fun wroteSuccessfully(name: String) {
        if (openReports.load() == 0) return
        reportLock.withLock {
            val _ = failingNames.remove(name)
            forgetIfQuiet(droppingNames, name)
            forgetIfQuiet(rejectingNames, name)
            countOpenReports()
        }
    }

    private fun forgetIfQuiet(reported: MutableMap<String, TimeMark>, name: String) {
        val last = reported[name] ?: return
        if (last.elapsedNow() < dropReportQuiet.load()) return
        val _ = reported.remove(name)
    }

    /**
     * Lets go of every removed sink that was closed or abandoned, and of every abandoned one whose stuck call has
     * returned and whose close has run. One caller waits for [lock] on behalf of all: were
     * each sink's worker to wait, a config changing faster than they get the lock would block one more thread per
     * removed sink.
     */
    internal fun pruneDone() {
        if (!pruneAsked.compareAndSet(expectedValue = false, newValue = true)) return
        lock.withLock {
            // Before looking, so a sink done too late to be seen here asks again.
            pruneAsked.store(false)
            pruneRetiring()
            pruneStalled()
        }
    }

    /**
     * Gives [LoggerConfig.onReport] what [typed] makes of [message], or writes [message] to standard error where that is
     * not set, where [typed] fails, and for what the app's own [LoggerConfig.onReport] causes, which could go on for
     * ever.
     */
    internal inline fun reportFailure(message: String, typed: (text: String) -> LoggerReport) {
        val onReport = config.value.onReport
        // Built only for an app that asks, as a class that first loads on a full stack or heap can fail.
        val report = if (onReport == null || isReporting) {
            null
        } else {
            try {
                typed(failureLines("$INTERNAL_TAG: $message"))
            } catch (_: Throwable) {
                null
            }
        }
        if (onReport == null || report == null) writeReport(message) else tell(onReport, report, message)
    }

    internal fun tell(
        onReport: (LoggerReport) -> Unit,
        report: LoggerReport,
        message: String,
    ) {
        isReporting = true
        try {
            onReport(report)
        } catch (e: Throwable) {
            keepInterrupt(e)
            writeReport(message)
            writeReport("onReport threw\n${e.stackTraceOrPlaceholder()}")
        } finally {
            isReporting = false
        }
    }

    internal fun writeReport(message: String) {
        try {
            report.load()("$INTERNAL_TAG: $message")
        } catch (_: Throwable) {
            // Standard error failing loses this one report, and the logger goes on: there is nowhere left to report it.
        }
    }

    /** Holds [entry] during a hold, or else [offer]s it. */
    private fun holdOrOffer(
        entry: LogEntry,
        writer: InstalledSink?,
        waits: WaitsForRoom?,
        sent: Sent = Sent(),
    ): WaitsForRoom? = if (isHolding.load() && hold(entry, writer, sent)) waits else offer(entry, writer, waits, sent)

    /**
     * Offers [entry] to every sink that takes it except [writer], the sink whose write logged it. Returns the full
     * queues it now waits for, with those in [waits]; null for none. The caller waits once it has offered everything,
     * so no sink is held up by another's full queue.
     *
     * @param sent notes how far this got, for a caller that finds it ended halfway.
     */
    private fun offer(
        entry: LogEntry,
        writer: InstalledSink?,
        waits: WaitsForRoom?,
        sent: Sent,
        mayWait: Boolean = true,
    ): WaitsForRoom? {
        if (isMendDue) mend()
        while (true) {
            val current = delivery.load()
            current.enter()
            try {
                // A config change in between retired the list this call joined, and may already have ended its intake.
                if (delivery.load() !== current) continue
                // An entry left waiting needs no count: its queue is full, so its sink is not done before it is in or
                // lost.
                beforeOffer?.invoke()
                val severity = entry.level.severity
                val time = entry.timestamp
                var all = waits
                val levels = current.levelsOf(entry.tag)
                sent.startWith(current, levels)
                current.forEachTaking(severity, levels) { index, sink ->
                    if (sink !== writer) {
                        try {
                            sent.next = index
                            all = sink.offer(entry, all, mayWait, sent)
                        } catch (e: Throwable) {
                            if (sent.next == index) sink.countFailed(time, e)
                        }
                    }
                }
                sent.next = Int.MAX_VALUE
                return all
            } finally {
                leave(current)
            }
        }
    }

    // Inline, since a full stack would fail a call to it before it could say that the count is off.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun leave(list: Delivery) {
        try {
            failAt?.invoke(Step.LEAVING)
            list.exit()
        } catch (_: Throwable) {
            list.isCountOff = true
            isMendDue = true
        }
    }

    /**
     * Repairs what a call that failed halfway may have left undone, in the lists and in every sink not done. Left to a
     * later call where this one fails as well.
     */
    internal fun mend() {
        try {
            isMendDue = false
            lock.withLock {
                endRetiredLists()
                // Those taken back stay.
                val _ = retiring.removeAll { it in publishedSinks.value }
                retiring.forEach { sink -> orMendLater { sink.goOnRetiring(retireTimeout.load()) } }
                (publishedSinks.value + retiring).forEach { sink ->
                    orMendLater { sink.worker.mend() }
                    orMendLater { sink.reportUnsaidLoss() }
                }
                orMendLater { publishDraining() }
            }
        } catch (_: Throwable) {
            isMendDue = true
        }
    }

    /** Holds [entry] for every sink but [writer], unless the hold ended meanwhile. */
    internal fun hold(entry: LogEntry, writer: InstalledSink?, sent: Sent = Sent()): Boolean {
        // An ArrayDeque whose removeFirst runs out of stack keeps a null, which the replay would fail on.
        requireStackRoom()
        return lock.withLock {
            if (!isHolding.load()) return false
            held.addLast(Held(entry, writer))
            sent.next = Int.MAX_VALUE
            failAt?.invoke(Step.HELD)
            if (held.size > MAX_HELD) {
                held.removeFirst()
                droppedFromThisHold++
                publishedHeldDropped.value += 1
            }
            true
        }
    }

    private fun endHold() {
        lock.withLock {
            if (!isHolding.load()) return
            val dropped = droppedFromThisHold
            if (dropped > 0) {
                replay(
                    internalEntry(
                        LogLevel.WARN,
                        "dropped the $dropped oldest held entries: more than $MAX_HELD were held",
                    ),
                    writer = null,
                )
            }
            held.forEach { replay(it.entry, it.writer) }
            held.clear()
            droppedFromThisHold = 0
            isHolding.store(false)
        }
    }

    /** [offer]s a held entry under [lock], where no call waits for room. */
    private fun replay(entry: LogEntry, writer: InstalledSink?) {
        val _ = offer(entry, writer, waits = null, Sent(), mayWait = false)
    }

    /** The configured sinks, the removed ones still draining, and what the removed ones done draining lost. */
    private fun waitedOn(): Waited = lock.withLock {
        if (isMendDue) mend()
        endRetiredLists()
        pruneRetiring()
        Waited(
            configured = publishedSinks.value,
            retiring = retiring.toList(),
            removedErrors = removedErrors.map { (val key, val value) -> Named(key, value) },
            keptLosses = keptLosses.toList(),
        )
    }

    /** Lets go of each removed sink done draining, keeping what it reports under its name. */
    private fun pruneRetiring() {
        if (retiring.none { it.isDone }) return
        for (sink in retiring) {
            val isStalled = sink.state.value == SinkState.Done.Abandoned && !sink.callsReturned.isCompleted
            if (isStalled && sink !in stalled) stalled += sink
        }
        // One whose lines Node.js holds stays, for the next flush or close to wait for, but no list shows it.
        val pruned = retiring.removeAll { sink ->
            (sink.isDone && sink.heldByNode == 0).also { done -> if (done) keepErrors(sink) }
        }
        // Listed as abandoned before it leaves draining, so a reader of both never misses it.
        publishedAbandoned.value = stalled.toList()
        publishDraining()
        if (pruned) forgetReports()
    }

    private fun pruneStalled() {
        if (stalled.removeAll { it.callsReturned.isCompleted }) {
            publishedAbandoned.value = stalled.toList()
            forgetReports()
        }
    }

    /** Forgets what was reported under each name that no sink of this logger has any more. */
    private fun forgetReports() {
        if (openReports.load() == 0) return
        val names = (publishedSinks.value + retiring + stalled).mapTo(mutableSetOf()) { it.name }
        reportLock.withLock {
            val _ = failingNames.retainAll(names)
            val _ = droppingNames.keys.retainAll(names)
            val _ = rejectingNames.keys.retainAll(names)
            countOpenReports()
        }
    }

    // Shown behind abandoned, so a reader of both never misses a sink that moves over.
    private fun publishDraining() {
        publishedDraining.value = retiring.filter { it.state.value == SinkState.Draining }
    }

    /** Keeps what [sink] lost after it was done, for an entry that reached it late. */
    internal fun keepLateLoss(sink: InstalledSink) {
        // One still listed is pruned later, which keeps this loss with the rest.
        lock.withLock { if (sink !in retiring) keepLoss(sink) }
    }

    private fun keepErrors(sink: InstalledSink) {
        sink.retiredWith?.let { keepError(sink, it) }
        keepLoss(sink)
    }

    private fun keepError(sink: InstalledSink, error: SinkError) {
        removedErrors[sink.name] = foldCloseErrors(
            removedErrors[sink.name].orEmpty() + error,
            maxOthers = MAX_KEPT_ERRORS,
        )
    }

    /** Keeps what the done [sink] lost and is not kept yet. */
    private fun keepLoss(sink: InstalledSink) {
        val lostInAll = sink.lostInAll
        keepError(sink, SinkError.Lost(lostInAll - sink.keptLostInAll))
        sink.keptLostInAll = lostInAll
        val lost = sink.takeLostSinceReport()
        if (lost == 0L) return
        // So an app that never flushes keeps few. A close waiting right now then leaves its share to the flush too.
        if (keptLosses.size >= MAX_KEPT_LOSSES) {
            val summed = sumByName(keptLosses.map { Named(it.name, it.count) })
            keptLosses.clear()
            summed.mapTo(keptLosses) { (val key, val value) -> KeptLoss(key, value) }
        }
        val kept = KeptLoss(sink.name, lost)
        keptLosses += kept
        sink.keptLosses += kept
    }

    /**
     * How many entries of [sink] were lost since the last flush or close. What a close dropped while [drain] waited
     * counts though that close reported it: the flush began before, and those entries were not written.
     */
    private fun takeLost(sink: InstalledSink, drain: Drain): Long {
        val taken = sink.takeLostSinceReport()
        val kept = sink.keptLosses.filter { it in keptLosses }.sumOf { it.count }
        return maxOf(taken, drain.droppedByCloseOf(sink) - kept)
    }

    private fun flushResult(
        drain: Drain,
        undrained: Map<InstalledSink, Pending>,
        heldByNode: Map<InstalledSink, Int> = emptyMap(),
    ): Result<Flushed, FlushError> {
        // Under the lock that moves a finished sink's loss into keptLosses, so each loss is taken once.
        val lost = lock.withLock {
            val taken = drain.sinks.map { Named(it.name, takeLost(it, drain)) } +
                keptLosses.map { Named(it.name, it.count) }
            keptLosses.clear()
            sumByName(taken).filterValues { it > 0 }
        }
        val stillQueued = pendingByName(
            drain.sinks.flatMap { sink ->
                listOfNotNull(undrained[sink], heldByNode[sink]?.let(Pending::TimedOut)).map { Named(sink.name, it) }
            },
        )
        return when {
            lost.isNotEmpty() -> Err(FlushError.Lost(lost, stillQueued))
            stillQueued.isEmpty() -> Ok(Flushed.FullyWritten)
            else -> Ok(Flushed.StillQueued(stillQueued))
        }
    }

    /**
     * What a flush without room returns, which changes nothing. A loss not reported yet waits for the next flush: its
     * name is listed here with a count of 0 if nothing else is left, as this must not say that all is well. With
     * [waitsForNode] the lines Node.js still holds count as not written.
     */
    internal fun flushedNothing(waitsForNode: Boolean = false): Result<Flushed, FlushError> {
        val pending = lock.withLock {
            unwritten(waitsForNode).filter { it.count > 0 || it.sink.hasLossToReport }.map { Named(it.sink.name, it.count) } +
                keptLosses.map { Named(it.name, 0) }
        }
        if (pending.isEmpty()) return Ok(Flushed.FullyWritten)
        return Ok(Flushed.StillQueued(pendingByName(pending.map { Named(it.name, Pending.TimedOut(it.value)) })))
    }

    /**
     * What a close without room returns, which changes nothing: no sink is closed, and the next close tells the loss.
     * For [waitsForNode] see [flushedNothing].
     */
    internal fun closedNothing(waitsForNode: Boolean = false): EmptyResult<CloseError> {
        val errors = lock.withLock {
            unwritten(waitsForNode).map { Named(it.sink.name, listOf(SinkError.TimedOut(it.count))) } +
                removedErrors.map { (val key, val value) -> Named(key, value) }
        }
        return closeResult(errors)
    }

    /** What each sink is yet to write, everything held included for those it goes to. Guarded by [lock]. */
    private fun unwritten(waitsForNode: Boolean): List<Unwritten> {
        val heldFor = publishedSinks.value.associateWith { held.size } + retiring.associateWith { 0 }
        return heldFor.map { (val sink = key, val held = value) ->
            Unwritten(sink, sink.queued + held + if (waitsForNode) sink.heldByNode else 0)
        }
    }

    private class Unwritten(val sink: InstalledSink, val count: Int)

    internal class Waited(
        configured: List<InstalledSink>,
        val retiring: List<InstalledSink>,
        val removedErrors: List<Named<List<SinkError>>>,
        val keptLosses: List<KeptLoss>,
    ) {
        /** What a flush or close waits for. */
        val draining: List<InstalledSink> = configured + retiring
    }

    private class Held(val entry: LogEntry, val writer: InstalledSink?)

    /** What a config change does with one sink of the new list. */
    private sealed interface Plan

    /** A sink in both lists, which keeps its handle. */
    private class Kept(val installed: InstalledSink) : Plan

    /** A new sink's properties, read once and checked. */
    private class Settings(
        val sink: LogSink,
        val name: String,
        val onFailure: SinkFailure,
        val capacity: Int,
        val drop: DropPolicy,
    ) : Plan {
        fun install(configured: ConfiguredSink, owner: Logger, scope: CoroutineScope, predecessor: Job?) =
            InstalledSink(configured, owner, name, onFailure, capacity, drop, predecessor, scope)
    }

    private fun settingsOf(sink: LogSink): Result<Settings, ConfigError> {
        val name = sink.name
        val settings = Settings(sink, name, sink.onFailure, sink.capacity, sink.drop)
        if (settings.capacity < 1) {
            return Err(ConfigError.Invalid(name, "capacity must be at least 1, was ${settings.capacity}"))
        }
        if (settings.onFailure.backoff.isNegative()) {
            return Err(ConfigError.Invalid(name, "backoff must not be negative, was ${settings.onFailure.backoff}"))
        }
        val atMost = (settings.onFailure as? SinkFailure.Retry)?.atMost
        if (atMost != null && atMost.isNegative()) {
            return Err(ConfigError.Invalid(name, "atMost must not be negative, was $atMost"))
        }
        val wait = settings.drop as? DropPolicy.Wait
        if (wait != null && (wait.max.isNegative() || wait.max.isInfinite())) {
            return Err(ConfigError.Invalid(name, "the wait for room must be finite and not negative, was ${wait.max}"))
        }
        sink.refusalOf(sink)?.let { return Err(ConfigError.Invalid(name, it)) }
        return Ok(settings)
    }
}

/**
 * One configured list of sinks with the settings each has, and how many log calls are still sending to it. Once a
 * config change retires it, the last of those calls ends it for each of its sinks. A removed sink is closed only when
 * every list that held it has ended, so no entry reaches a closed queue.
 */
internal class Delivery(
    private val sinks: List<InstalledSink>,
    configs: List<SinkConfig>,
) {
    // Fields, as a log call that found the stack full reads them.
    @JvmField
    val taking: Array<InstalledSink> = sinks.toTypedArray()

    private val levels = SinkLevels(IntArray(sinks.size) { configs[it].level.severity })

    /** Null when no sink has a level for a tag, which spares each log call the look at its tag. */
    private val byTag = if (configs.any { it.tags.isNotEmpty() }) TagLevels(configs) else null

    /** The least severe level each sink takes for any tag, for a failed call with no room to look at its tag. */
    @JvmField
    val allLevels: SinkLevels = byTag?.leastSevere ?: levels

    /** The least severe level any sink takes for any tag, so a call below it returns without a look at its tag. */
    @JvmField
    val lowest: Int = allLevels.lowest

    private val senders = AtomicInt(0)
    private val retired = AtomicBoolean(false)

    val isRetired: Boolean
        get() = retired.load()

    /** Until when something ends this list whatever [senders] says; null while nothing does. */
    val watchedUntil = AtomicReference<TimeMark?>(null)

    /** Whether a log call ended without leaving, so [senders] never gets to zero. No atomic, as [Logger.isMendDue]. */
    @JvmField
    @Volatile
    var isCountOff = false

    val hasEnded = AtomicBoolean(false)

    /** To call before a log call can send through this list, so that no sink of it is closed before it ends. */
    fun open() = sinks.forEach { it.listOpened(this) }

    /** The least severe level each sink takes for [tag]. */
    fun levelsOf(tag: String): SinkLevels = byTag?.of(tag) ?: levels

    /**
     * The least severe level the sink at [index] takes for [tag], from [known], the levels for that tag, if it is not
     * null. For a failed call: it makes no object and never throws.
     */
    // Inline, since a full stack would fail a call to it.
    @Suppress("NOTHING_TO_INLINE")
    inline fun leastSevereOf(index: Int, tag: String, known: SinkLevels?): Int {
        if (known != null) return known.severities[index]
        return try {
            severityOf(index, tag)
        } catch (_: Throwable) {
            allLevels.severities[index]
        }
    }

    /** The least severe level the sink at [index] takes for [tag]. Makes no object. */
    fun severityOf(index: Int, tag: String): Int = byTag?.severityOf(index, tag) ?: levels.severities[index]

    /** Runs [block] for every sink whose level in [levels] takes [severity], with its place in [taking]. */
    inline fun forEachTaking(
        severity: Int,
        levels: SinkLevels,
        block: (Int, InstalledSink) -> Unit,
    ) {
        var index = 0
        while (index < taking.size) {
            if (severity >= levels.severities[index]) block(index, taking[index])
            index++
        }
    }

    fun enter() {
        senders += 1
    }

    fun exit() {
        if (senders.decrementAndFetch() == 0) endIfRetired()
    }

    /** Ends this list once no log call sends through it any more. A newer list is in force already. */
    fun retire() {
        retired.store(true)
        endIfRetired()
    }

    /** Ends this list once it is retired and its last call left, which one that failed halfway may do once more. */
    fun endIfRetired() {
        if (!retired.load()) return
        // Re-read after retired: a sender may have entered since the exit that hit zero, and its exit ends the list.
        if (senders.load() != 0 && !isCountOff) return
        if (hasEnded.load()) return
        sinks.forEach { it.listEnded(this) }
        hasEnded.store(true)
    }
}

/**
 * How far a log call got in offering its entry to the sinks of [list], in their order. An object of its own, since on
 * the JVM a full heap can end the methods that offer it, and all they know with them, once a queue has the entry.
 */
internal class Sent {
    // Fields, as a full stack has no room for a call.
    /** Null until the call begins to offer. */
    @JvmField
    var list: Delivery? = null

    /** The least severe level each sink of [list] takes for the entry's tag. */
    @JvmField
    var levels: SinkLevels? = null

    /** The first sink that may still lack the entry, past all of them once it is held. Its queue moves this on. */
    @JvmField
    var next: Int = 0

    fun startWith(list: Delivery, levels: SinkLevels) {
        next = 0
        this.list = list
        this.levels = levels
    }
}

/** The process-wide logger, starting with one [PlatformSink]. Change its sinks with [Logger.configure]. */
public val Log: Logger
    get() = (if (hasMadeLog) MakingLog.made.load() else null) ?: makeLog()

// Read before [MakingLog], which would otherwise load on the stack of whoever first names [Log]. Without an
// initializer: one that failed on a full stack or heap would break this file for good, and Log with it. Another thread
// that sees this too late only comes by [makeLog].
private var hasMadeLog = false

/**
 * Makes [Log], outside any initializer, so that after a try that failed the next use makes another. No lock is held
 * meanwhile: of several threads that make one, the first to finish wins, and the others' is never used.
 */
private fun makeLog(): Logger {
    makeRoomForLog()
    // Where that had another thread make it, this one may have no stack left to make its own.
    MakingLog.made.load()?.let { return it }
    MakingLog.before.load()?.invoke()
    val made = Logger()
    val _ = MakingLog.made.compareAndSet(null, made)
    hasMadeLog = true
    return MakingLog.made.load() ?: made
}

/** Loaded only once there is room to make [Log]. */
internal object MakingLog {
    val made = AtomicReference<Logger?>(null)

    /** Runs as [Log] is made, so a test can fail that or hold it up. */
    val before = AtomicReference<(() -> Unit)?>(null)
}

internal val SinkFailure.backoff: Duration
    get() = when (this) {
        is SinkFailure.Drop -> backoff
        is SinkFailure.Retry -> backoff
    }

/** The pause after a first failure. */
internal val SinkFailure.firstPause: Duration
    get() = if (this is SinkFailure.Retry && atMost != null) minOf(backoff, atMost) else backoff

/**
 * The pause before the next try, with [failures] in a row before the one it follows. With a limit it is shortened by a
 * quarter of [spread], a number from 0 to 1.
 */
internal fun SinkFailure.Retry.pauseAfter(failures: Int, spread: Double): Duration {
    if (atMost == null) return backoff
    val doubled = backoff * (1 shl failures.coerceIn(0, MAX_DOUBLINGS))
    return minOf(doubled, atMost) * (1 - spread / 4)
}

/** As often as one can double as an Int; a second is 34 years by then. */
private const val MAX_DOUBLINGS = 30
