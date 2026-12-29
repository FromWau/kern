@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.getOrElse
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmField
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** How many entries [Logger.holdUntilConfigured] holds; past that the oldest give way. */
private const val MAX_HELD = 1024

/**
 * Sends each entry to the [LogSink]s in its [config]. A log call checks the levels, builds the message and queues the
 * entry for each sink that takes it, then returns. It never suspends, and never throws unless the stack or the memory
 * is full. It never waits for a sink to write, unless that sink's [LogSink.drop] is [DropPolicy.Wait]; it may wait
 * briefly for a lock while it queues the entry or during a hold. Each sink writes on its own worker, so a slow disk or
 * a failing network holds up nothing but that sink.
 *
 * Logging catches what your code throws, so a throw there does not end your app, and logging goes on up to a crash: a
 * message block, a sink's write or close, a field value's `toString()`, a throwable's message. Each throw is logged
 * with its stack trace, to standard error and to the other sinks: a sink's throw once until it writes again, a value's
 * once per field and kind of throw for each sink. [configure] is setup, and does not catch what its block throws.
 *
 * A log call that finds the stack or the memory full drops its entry and counts it for each sink that would have taken
 * it, as [DropCause.NO_ROOM]. The next write of such a sink begins with a warning saying how many it lost.
 *
 * ```kotlin
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(StderrSink(format = LogFormat.JSON))) }
 *     .onError { error -> System.err.println("no JSON log: $error") }
 * Log.tag("Scanner").i("count" to files.size) { "scan complete" }
 * Log.close()   // on the way out: waits for each sink's queue, then closes that sink
 *     .onError { failed -> System.err.println("some logs were not written: $failed") }
 * ```
 *
 * A new logger starts with one [PlatformSink], as [Log] does. Use [Log] unless you need a second, independent
 * logger. Safe to call from any thread.
 *
 * Collect its flows on a dispatcher of your own. A collector that is resumed in place, as on `Dispatchers.Unconfined`,
 * runs on the thread that makes the change, a sink's worker included, so it must not block.
 */
public class Logger {
    /**
     * What log calls send to. A field and no atomic, as a log call that found the stack full reads it, with no room
     * for a call. Written by [configure] alone, under [configuring].
     */
    @JvmField
    @Volatile
    internal var inForce: Delivery = Delivery(LoggerConfig(emptyList()), emptyList())

    internal val reporter = Reporter { inForce.config.onReport }

    // Not Dispatchers.Default, whose threads an app can hold: a worker waiting for one would keep each removed sink in
    // memory. The handler gets what a task of the logger's fails with, which would otherwise end an app on Android.
    private val scope = CoroutineScope(
        SupervisorJob() +
            sinkDispatcher() +
            CoroutineExceptionHandler { context, thrown -> taskFailed(context, thrown) },
    )

    /** One element: the [NoRoomCounts.cells] in force, for an entry that finds no room before more is known of it. */
    @JvmField
    internal val noRoomInForce: Array<IntArray> = arrayOf(inForce.noRoom.cells)

    /** Each level at the place of its severity, for a log call with no room for a call to ask for either. */
    @JvmField
    internal val levels: Array<LogLevel> = LogLevel.entries.toTypedArray()

    // Held by configure alone, around the code of the app's it runs, so nothing but another configure waits for that.
    private val configuring = Lock()

    // Guards the fields below. No code of the app's runs under it, or that code could block all logging.
    private val lock = Lock()

    // Removed sinks that may still call their sink, or hold lines at Node.js, oldest removal first.
    private var retiring = emptyList<InstalledSink>()

    // Whether one of those may lack a task that could not be started, or unsettled found no room. A field, as every
    // entry sent looks at it.
    @Volatile
    private var isAnyBehind = false

    // The last change of the config, until all that follows from it is done. Set and cleared under lock. A log call, a
    // flush or a close looks at it only where isAnyBehind.
    @Volatile
    private var unsettled: Change? = null

    // The entries held, oldest first. Linked by plain fields, so that one is in or out in one step: an ArrayDeque that
    // finds no room halfway is broken for good.
    private var firstHeld: Held? = null
    private var lastHeld: Held? = null
    private var heldCount = 0
    private var droppedFromThisHold = 0L
    private var droppedFromHolds = 0L

    /** Whether entries are held. A field, as every log call looks at it. Written under [lock]. */
    @JvmField
    @Volatile
    internal var isHolding: Boolean = false

    // Made ahead, as there is no memory for them when they are needed.
    private val noRoomToFlush: Result<Flushed, FlushError> = Err(FlushError.NoRoom)
    private val noRoomToClose: EmptyResult<CloseError> = Err(CloseError.NoRoom)
    private val noRoomToConfigure: Result<Unit, ConfigError> = Err(ConfigError.NoRoom)
    private val configured: Result<Unit, ConfigError> = Ok(Unit)

    private val publishedConfig = MutableStateFlow(inForce.config)
    private val publishedSinks = MutableStateFlow(inForce.sinks)
    private val publishedHeldDropped = MutableStateFlow(0L)

    /** The sinks the logger sends its entries to, each with the settings in force. Change it with [configure]. */
    public val config: StateFlow<LoggerConfig> = publishedConfig

    /** A handle for each sink in [config], in the same order, which is the order each entry reaches them. */
    public val sinks: StateFlow<List<InstalledSink>> = publishedSinks

    /** How many entries [holdUntilConfigured] dropped because more than 1024 were held at once. */
    public val heldDropped: StateFlow<Long> = publishedHeldDropped

    init {
        // The JVM loads the class this looks for as it first looks, and a load that failed on a full stack fails for
        // ever.
        val _ = Throwable().isNoRoom
        // Not configure, whose NoRoom would leave a logger without a sink: one that cannot be made throws instead.
        val _ = configuring.withLock { change(LoggerConfig(), SinkTerms(), Progress()) }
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
     * to the new list's sinks by their new ones. A removed sink waits for a log call under way, but for no more
     * than five seconds: a call that stands still for longer, as on a thread that a debugger holds, loses its entry to
     * that sink, which counts it as lost.
     *
     * A sink in both lists, the same object, keeps its [InstalledSink], with its queue and health, and takes the
     * settings its [ConfiguredSink] has now. An added sink starts taking entries.
     *
     * A removed sink takes no further entries, writes what it had queued and is then closed, all on its own worker
     * within five seconds, or longer for a [SuspendingSink] with a longer timeout; this call does not wait for that.
     * What is not written by then is lost. A close that begins only then has one more second. A sink whose write or
     * close has still not returned is [SinkState.Done.Abandoned]: the logger waits for it no more. What a removed sink
     * lost in all is reported once, as it is done. Its handle is of no use for a [InstalledSink.close] from the removal
     * on. Added back, the same object gets a new handle with an empty queue, but it is refused with
     * [ConfigError.StillInUse] while a call into it may still run, and on Node.js also while Node holds console lines
     * of it for a pipe.
     *
     * Unlike logging, configuring catches nothing but one kind of throw: any other from [transform], or from a new
     * sink's [LogSink.name], [LogSink.onFailure], [LogSink.capacity] or [LogSink.drop], read here on your thread,
     * reaches you with nothing changed. The list and each [SinkConfig.tags] are copied first, so changing them later
     * changes nothing here.
     *
     * That one is of a full stack or memory: then this returns [ConfigError.NoRoom] with nothing changed, or it makes
     * the change, and what it had no room to do for a removed sink is done by the next flush or close, or the next log
     * call that some sink takes. The same throw of your own cannot be told from it. So every `VirtualMachineError` on
     * the JVM and Android, every `OutOfMemoryError` on native, and on JS every `RangeError`, such as that of
     * `ByteArray(-1)`, and Firefox's `InternalError` become [ConfigError.NoRoom] where they come out of [transform] or
     * such a property.
     *
     * @param transform makes the new config from the current one. It runs once, and one call at a time, so two calls
     *   from different threads never undo each other's change. Only another configure waits for it: until it returns,
     *   logging goes on to the old sinks, and a [flush] or [close] covers those alone. A configure called from inside
     *   it applies at once, and then what the outer one returns replaces it. A throw from this block is not caught,
     *   but for what looks like a full stack or memory: a `VirtualMachineError` on the JVM and Android, an
     *   `OutOfMemoryError` on native and a `RangeError` or Firefox's `InternalError` on JS become [ConfigError.NoRoom].
     * @return [ConfigError.NameTaken] when two sinks in the new list share a name, the same sink listed twice
     *   included, [ConfigError.StillInUse] when a new sink was removed from this logger and is still in use, or
     *   [ConfigError.Invalid] when a new sink's capacity is below one, its backoff is negative, its [DropPolicy.Wait]
     *   is negative or infinite, it wraps a [SuspendingSink] with `by`, or reading its batch, gather or timeout throws,
     *   or when any sink's [SinkConfig.tags] hold a tag with an empty part, such as `net.`. Or [ConfigError.NoRoom].
     *   Nothing changes then. A name may be reused by a new sink when the change removes the old one.
     */
    public fun configure(transform: (LoggerConfig) -> LoggerConfig): Result<Unit, ConfigError> =
        changing({ SinkTerms() }, transform)

    /** [configure] that gives the sinks it adds [terms]. */
    internal fun configureOn(
        terms: SinkTerms,
        transform: (LoggerConfig) -> LoggerConfig,
    ): Result<Unit, ConfigError> = changing({ terms }, transform)

    // Inline, so that the call of the app's itself catches that there is no room to begin.
    private inline fun changing(
        terms: () -> SinkTerms,
        noinline transform: (LoggerConfig) -> LoggerConfig,
    ): Result<Unit, ConfigError> {
        var progress: Progress? = null
        return orWithoutRoom(
            call = {
                val begun = Progress()
                progress = begun
                configuring.withLock { change(transform(inForce.config), terms(), begun) }
            },
            failed = { thrown ->
                when {
                    progress?.isInForce == true -> configured
                    thrown.isNoRoom -> noRoomToConfigure
                    else -> throw thrown
                }
            },
        )
    }

    /** How far a call of [configure] got, for it to know once it has no room left for a call. */
    private class Progress {
        @JvmField
        var isInForce: Boolean = false
    }

    /** Makes [next] the config, reading the properties of its new sinks before any lock that others wait for. */
    private fun change(next: LoggerConfig, terms: SinkTerms, progress: Progress): Result<Unit, ConfigError> {
        // The app may still change its list and the tags in it, also while this reads them.
        val sinks = next.sinks.toList().map { it.copy(config = it.config.withOwnTags()) }
        for ((val sink, val config) in sinks) {
            val unnamed = config.tags.keys.firstOrNull { it.hasEmptyPart() } ?: continue
            val name = inForce.sinks.firstOrNull { it.sink === sink }?.name ?: sink.name
            return Err(ConfigError.Invalid(name, "a tag needs a name in each part between dots, was \"$unnamed\""))
        }
        val read = mutableListOf<Settings>()
        while (true) {
            val current = inForce
            val planned = sinks.map { (val sink) ->
                current.sinks.firstOrNull { it.sink === sink }?.let { Kept(it) }
                    ?: read.firstOrNull { it.sink === sink }
                    ?: settingsOf(sink).getOrElse { return Err(it) }.also { read += it }
            }
            // Not so only when a property read just now configured this logger itself, which each sink's do once.
            if (inForce === current) return apply(next.copy(sinks = sinks), current, planned, terms, progress)
        }
    }

    /**
     * Puts [next] in force in place of [current]. All that may fail comes before anything changes, or is made up for by
     * [catchUp].
     */
    private fun apply(
        next: LoggerConfig,
        current: Delivery,
        planned: List<Plan>,
        terms: SinkTerms,
        progress: Progress,
    ): Result<Unit, ConfigError> {
        // The next change has no place to note what is left of this one.
        unsettled?.let { if (!retire(it)) return noRoomToConfigure }
        val names = mutableSetOf<String>()
        planned.forEach { if (!names.add(it.name)) return Err(ConfigError.NameTaken(it.name)) }
        planned.forEach { plan ->
            if (plan is Settings && isInUse(plan.sink)) return Err(ConfigError.StillInUse(plan.name))
        }
        val installed = planned.mapIndexed { index, plan ->
            when (plan) {
                is Kept -> plan.installed
                is Settings -> plan.install(next.sinks[index], this, scope, terms)
            }
        }
        val following = Delivery(next, installed)
        val removed = current.sinks.filter { it !in installed }
        val change = Change(current, removed, terms.retireTimeout)
        // Of no effect while current is in force.
        following.follow(current)
        val noRoom = following.noRoom.cells
        val replacedCounts = current.noRoom
        installed.forEachIndexed { place, sink -> sink.runner.countIn(following.noRoom, place, replacedCounts) }
        lock.withLock {
            val nowRetiring = retiring.filterNot { it.isOver } + removed
            // Plain fields from here on, as nothing may fail once one of them has changed.
            retiring = nowRetiring
            unsettled = change
            inForce = following
            // After that, whose write has the counters seen whole by a log call that reads this without a lock.
            noRoomInForce[0] = noRoom
            progress.isInForce = true
        }
        orWithoutRoom(call = { settle(change) }, failed = { isAnyBehind = true })
        if (isAnyBehind) catchUp()
        return configured
    }

    /**
     * Has the sinks and the flows follow the config in force, of which [change] is the last. Every step looks at what
     * is in force now, so this may be done again, and by any thread.
     */
    private fun settle(change: Change) {
        var isDone = retire(change)
        orWithoutRoom(
            call = {
                configureRunners()
                // Each looks again, as a collector resumed in place may have configured the logger meanwhile.
                inForce.sinks.forEach(InstalledSink::showConfig)
                publishedConfig.update { inForce.config }
                publishedSinks.update { inForce.sinks }
                forgetOver()
            },
            failed = { isDone = false },
        )
        if (!isDone) {
            isAnyBehind = true
            return
        }
        lock.withLock { if (unsettled === change) unsettled = null }
    }

    /** Gives each sink the settings in force, those of a change that comes in between included. */
    private fun configureRunners() {
        do {
            val current = inForce
            current.sinks.forEachIndexed { index, sink -> sink.runner.configure(current.config.sinks[index]) }
        } while (inForce !== current)
    }

    /** Has the config that [change] replaced end, and its removed sinks with it. False where there is no room. */
    private fun retire(change: Change): Boolean {
        if (change.isRetired) return true
        orWithoutRoom(
            call = {
                val replaced = change.replaced
                change.removed.forEach { it.markRemoved() }
                replaced.retire(change.endBy) {
                    change.removed.forEach { it.remove(change.removedAt) }
                    if (change.removed.any { it.runner.isBehind }) isAnyBehind = true
                }
                replaced.finish()
                if (replaced.isFirstOfWaiting || replaced.isUnfinished) endLater(replaced)
                change.isRetired = !replaced.isUnfinished
            },
            failed = {},
        )
        return change.isRetired
    }

    /** That a config took the place of [replaced], and [removed] are the sinks it does not have. */
    private class Change(
        val replaced: Delivery,
        val removed: List<InstalledSink>,
        retireTimeout: Duration,
    ) {
        val removedAt = TimeSource.Monotonic.markNow()
        val endBy = removedAt + (removed.minOfOrNull { it.terms.retireTimeout } ?: retireTimeout)

        /** Whether the end of [replaced] is certain. */
        @Volatile
        var isRetired = false
    }

    /** Whether a handle removed before may still call [sink], which allows only one call at a time. */
    private fun isInUse(sink: LogSink): Boolean = lock.withLock { retiring.any { it.sink === sink && !it.isOver } }

    /**
     * Ends [first] and those that wait for it in time, though a log call that sends through one stands still, or ended
     * without leaving it. One task for all of them, as thousands may wait for one call.
     */
    private fun endLater(first: Delivery) {
        try {
            // Not on the scope's own dispatcher, whose thread the reports need.
            val _ = scope.launch(sinkDispatcher()) {
                var list: Delivery? = first
                while (list != null) {
                    val by = list.endBy ?: return@launch
                    waitInTask(list.ended, by)
                    list.end()
                    list.finish()
                    list = list.next
                }
            }
        } catch (_: Throwable) {
            first.end()
        }
    }

    /** Does what a change of the config and the removal of a sink had no room for. */
    private fun catchUp() {
        isAnyBehind = false
        orWithoutRoom(
            call = {
                unsettled?.let(::settle)
                val behind = lock.withLock { retiring }.filter { it.runner.isBehind }
                behind.forEach { it.runner.catchUp() }
                if (behind.any { it.runner.isBehind }) isAnyBehind = true
            },
            failed = { isAnyBehind = true },
        )
    }

    /** [catchUp] if there may be anything to do. Not under [lock], as it resumes the collectors of the app. */
    internal fun catchUpIfBehind() {
        if (isAnyBehind) catchUp()
    }

    /** Lets go of the removed sinks that are over, and of what was reported under names no sink has any more. */
    internal fun forgetOver() {
        val names = lock.withLock {
            retiring = retiring.filterNot { it.isOver }
            (inForce.sinks + retiring).mapTo(mutableSetOf()) { it.name }
        }
        reporter.forgetAllBut(names)
    }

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
        lock.withLock { isHolding = true }
    }

    /**
     * Ends a hold, if any, then waits up to [timeout] for every sink to write what was queued before this call, a sink
     * removed by [configure] and still writing what it had queued included. A sink waiting out a [SinkFailure.Retry]
     * backoff tries again at once; a write that fails under Retry while flush waits ends the wait for that sink, and
     * its entries stay queued for the next retry. A write that fails under [SinkFailure.Drop] loses its entry, which
     * the flush reports as lost, and flush goes on waiting for the rest.
     *
     * Called from inside a sink's write, close or transform it flushes nothing and returns
     * [FlushError.CalledFromSink] at once. On an interrupted thread it waits as usual, and the thread keeps its
     * interrupt.
     *
     * On JS and Wasm, where a thread cannot wait, it writes the queued entries itself before it returns, until
     * [timeout] has passed. A write that fails under Retry is tried once more at once. It cannot wait for a
     * [SuspendingSink]: it starts no send, and reports what that sink holds as still queued.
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
     * @return [Flushed.FullyWritten] once every sink wrote everything queued before the call, or
     *   [Flushed.StillQueued] with a [Pending] for each sink name that still holds entries: [Pending.GaveUp] with
     *   the failure of a Retry write, or [Pending.TimedOut] when the time ran out. [FlushError.Lost] once a sink lost
     *   anything since it was added, with how many entries each did and the sinks still holding entries. Or
     *   [FlushError.CalledFromSink] or [FlushError.NoRoom].
     */
    public fun flush(timeout: Duration): Result<Flushed, FlushError> = orWithoutRoom(
        call = {
            steppingSink?.let { return Err(FlushError.CalledFromSink(it.name)) }
            val ends = beginFlush(timeout.fromNow()).map { Ended(it.sink, it.asked?.block()) }
            flushResult(ends)
        },
        failed = { failedToFlush() },
    )

    /** [flush] for up to five seconds. */
    // A function of its own, as the default of a parameter is worked out before a full stack can be caught.
    public fun flush(): Result<Flushed, FlushError> =
        orWithoutRoom(call = { flush(5.seconds) }, failed = { noRoomToFlush })

    /**
     * [flush] without blocking a thread, on every platform: ends a hold, if any, and suspends until every sink has
     * written what was queued before this call, for up to [timeout]. The timeout runs in real time, even under
     * `runTest`'s virtual clock.
     *
     * On Node.js it then also waits, within the same [timeout], until Node has written the console lines of these
     * sinks. Those it still holds as the time runs out are reported as [Pending.TimedOut], and may yet be written.
     * Those it could not write, as to a pipe whose reader is gone, are reported as lost.
     *
     * On a full stack on JS it may throw the engine's error, a `RangeError` or Firefox's `InternalError`, where [flush]
     * returns [FlushError.NoRoom].
     *
     * @return what [flush] returns.
     */
    public suspend fun awaitFlushed(timeout: Duration = 5.seconds): Result<Flushed, FlushError> = orWithoutRoom(
        call = {
            steppingSink?.let { return Err(FlushError.CalledFromSink(it.name)) }
            val by = timeout.fromNow()
            val ends = beginFlush(by).awaitAll()
            val heldByNode = awaitNode(ends.map { it.sink }, by)
            flushResult(ends, heldByNode)
        },
        failed = { thrown ->
            if (!thrown.isNoRoom && thrown is CancellationException) throw thrown
            failedToFlush()
        },
    )

    // Inline, as there is no room for a call. What was asked of the removed sinks may not have reached them.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun failedToFlush(): Result<Flushed, FlushError> {
        isAnyBehind = true
        return noRoomToFlush
    }

    /**
     * Ends a hold, if any, waits up to [timeout] for every sink's queue, a sink removed by [configure] and still
     * writing included, then closes each sink. A write that fails under [SinkFailure.Retry] is tried again after
     * the sink's backoff until it is written or the time runs out; then the entries still queued are dropped,
     * counted in [SinkHealth.dropped], before the sink is closed. On an interrupted thread it waits as usual, and the
     * thread keeps its interrupt. Every sink stays configured and takes the next entry, so call this where your app
     * exits, not to stop logging.
     *
     * It returns by its timeout, or at most a second after it, whatever a sink does in its write or close: each sink
     * is closed on its own worker, all of them side by side, and one that has not finished by then is reported as
     * [SinkError.TimedOut]. A sink that hangs keeps no program alive. A sink stays closed until something is written
     * to it: a close that finds it closed returns the same result without calling its [LogSink.close] again, and one
     * that finds it closing waits for that.
     *
     * With no time, such as `close(Duration.ZERO)`, it drops what is queued before it returns and starts no write of
     * it. Only a write already under way goes on, and the warning that says how many a sink dropped may still be
     * written.
     *
     * Called from inside a sink's write, close or transform it closes nothing and returns
     * [CloseError.CalledFromSink] at once.
     *
     * On JS and Wasm, where a thread cannot wait, it writes the queued entries itself before it returns, until
     * [timeout] has passed. A write that fails under Retry is tried once more at once; when that fails too, the entries
     * of that sink still queued are dropped. The sinks' own code runs on your thread there, so a sink's close that
     * never returns cannot be cut off. It cannot wait for a [SuspendingSink]: it starts no send, and what that sink
     * holds is reported as [SinkError.TimedOut], still goes out while the program runs, and is dropped once [timeout]
     * has passed. [awaitClosed] waits for it.
     *
     * On Node.js on Linux and macOS, Node may still hold console lines for a pipe when this returns, and a call to
     * `process.exit()` then loses them. This cannot wait for that and counts them as written: end with [awaitClosed],
     * or let `main` return instead of calling `process.exit()`.
     *
     * @return `Ok` only when every sink wrote everything queued before the call, never lost an entry since it was
     *   added, and closed cleanly, so this result alone can set an exit status. Otherwise [CloseError.Failed] with each
     *   other sink's errors by name. First [SinkError.TimedOut] when the time ran out, or else the error the sink's
     *   own close returned. Then [SinkError.Lost] with every entry the sink lost since it was added. Or
     *   [CloseError.CalledFromSink] or [CloseError.NoRoom].
     */
    public fun close(timeout: Duration): EmptyResult<CloseError> = orWithoutRoom(
        call = {
            closing { closeResultOf(beginClose(timeout.fromNow()).map { Ended(it.sink, it.asked?.block()) }) }
        },
        failed = {
            isAnyBehind = true
            noRoomToClose
        },
    )

    /** [close] for up to five seconds. */
    // As flush().
    public fun close(): EmptyResult<CloseError> =
        orWithoutRoom(call = { close(5.seconds) }, failed = { noRoomToClose })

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
     * On a full stack on JS it may throw the engine's error, a `RangeError` or Firefox's `InternalError`, where [close]
     * returns [CloseError.NoRoom].
     *
     * @return what [close] returns.
     */
    public suspend fun awaitClosed(timeout: Duration = 5.seconds): EmptyResult<CloseError> = closing {
        val by = timeout.fromNow()
        val ends = beginClose(by).awaitAll()
        val heldByNode = awaitNode(ends.map { it.sink }, by)
        closeResultOf(ends, heldByNode)
    }

    private fun closeResultOf(
        ends: List<Ended<EmptyResult<SinkError>>>,
        heldByNode: Map<InstalledSink, Int> = emptyMap(),
    ): EmptyResult<CloseError> {
        val errors = ends.map { end ->
            val answer = end.answer
            if (answer == null) {
                isAnyBehind = true
                return noRoomToClose
            }
            end.sink.closeErrors(answer, heldByNode[end.sink] ?: 0)
        }
        return closeResult(errors)
    }

    /** What [close] returns, or why it must not run or could not. */
    internal inline fun closing(close: () -> EmptyResult<CloseError>): EmptyResult<CloseError> = orWithoutRoom(
        call = {
            val inside = steppingSink
            if (inside == null) close() else Err(CloseError.CalledFromSink(inside.name))
        },
        failed = { thrown ->
            if (!thrown.isNoRoom && thrown is CancellationException) throw thrown
            isAnyBehind = true
            noRoomToClose
        },
    )

    /** Asks every sink at once to write what it holds, for the answers to be waited for one after the other. */
    private fun beginFlush(by: TimeSource.Monotonic.ValueTimeMark): List<Asking<FlushEnd>> {
        catchUpIfBehind()
        endHold()
        return sinksToWaitFor().map { Asking(it, it.runner.flush(by)) }
    }

    /** As [beginFlush], to write what it holds and close. */
    private fun beginClose(by: TimeSource.Monotonic.ValueTimeMark): List<Asking<EmptyResult<SinkError>>> {
        catchUpIfBehind()
        endHold()
        return sinksToWaitFor().map { Asking(it, it.runner.close(by)) }
    }

    /** The configured sinks, and the removed ones that are not done. What a done one lost was reported then. */
    private fun sinksToWaitFor(): List<InstalledSink> = lock.withLock {
        inForce.sinks + retiring.filter { !it.runner.isDead || it.heldByNode > 0 }
    }

    /** @param asked null where there was no room to ask. */
    private class Asking<T : Any>(val sink: InstalledSink, val asked: Asked<T>?)

    /** @param answer null where there was no room to ask or to wait. */
    private class Ended<T : Any>(val sink: InstalledSink, val answer: T?)

    private suspend fun <T : Any> List<Asking<T>>.awaitAll(): List<Ended<T>> = try {
        // A cancelled caller has still asked, but gets no answer, even where all are there.
        currentCoroutineContext().ensureActive()
        map { Ended(it.sink, it.asked?.await()) }
    } catch (e: CancellationException) {
        forEach { it.asked?.cancel() }
        throw e
    }

    private fun flushResult(
        ends: List<Ended<FlushEnd>>,
        heldByNode: Map<InstalledSink, Int> = emptyMap(),
    ): Result<Flushed, FlushError> {
        if (ends.any { it.answer == null }) return failedToFlush()
        val lost = lostByName(ends.mapNotNull { end -> end.sink.loss()?.let { Named(end.sink.name, it) } })
        val stillQueued = pendingByName(
            ends.flatMap { end ->
                listOfNotNull(
                    (end.answer as? FlushEnd.StillQueued)?.pending?.takeIf { it.count > 0 },
                    heldByNode[end.sink]?.let(Pending::TimedOut),
                ).map { Named(end.sink.name, it) }
            },
        )
        return when {
            lost.isNotEmpty() -> Err(FlushError.Lost(lost, stillQueued))
            stillQueued.isEmpty() -> Ok(Flushed.FullyWritten)
            else -> Ok(Flushed.StillQueued(stillQueued))
        }
    }

    /** Names the source of the entries you are about to log: `Log.tag("Scanner").i { "done" }`. */
    public fun tag(tag: String): TaggedLogger = TaggedLogger(tag, this)

    /**
     * Logs one entry. Prefer [tag], which reads better at a call site.
     *
     * @param message built only when at least one configured sink takes [level], or at once during a hold. A throw
     *   from this block is caught and logged with its stack trace, to standard error and to the sinks; the logger
     *   never throws. The entry is logged with `<message threw ...>` in its place.
     */
    public fun log(tag: String, level: LogLevel, message: () -> String) {
        orWithoutRoom(
            call = {
                val fields = emptyMap<String, Any?>()
                logEntry(tag, level, null, null, fields, copyFields = false, bound = null, at = null, message)
            },
            failed = { countNoRoom(noRoomInForce[0], noRoomCell(severityIn(levels, level))) },
        )
    }

    /**
     * Logs one entry with all it can have, for one forwarded from elsewhere.
     *
     * @param throwable written with its stack trace under the message; null for none.
     * @param error written after the fields; null for none.
     * @param fields structured values; see [TaggedLogger] for how each type is written. The entry keeps a copy of the
     *   map, so you may change it once this returns; the values are kept as they are.
     * @param at the time the entry happened; null for now.
     * @param message built only when at least one configured sink takes [level], or at once during a hold. A throw
     *   from this block is caught and logged with its stack trace, to standard error and to the sinks; the logger
     *   never throws. The entry is logged with `<message threw ...>` in its place and [throwable] as it was given.
     */
    // Inline, as what fills in the defaults of any other function is a function of its own, outside of the catch.
    @Suppress("NOTHING_TO_INLINE")
    public inline fun log(
        tag: String,
        level: LogLevel,
        throwable: Throwable? = null,
        error: ResultError? = null,
        fields: Map<String, Any?> = emptyMap(),
        at: Instant? = null,
        noinline message: () -> String,
    ): Unit = logWith(tag, level, throwable, error, fields, at, message)

    @PublishedApi
    internal fun logWith(
        tag: String,
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Map<String, Any?>,
        at: Instant?,
        message: () -> String,
    ) {
        orWithoutRoom(
            call = { logEntry(tag, level, throwable, error, fields, copyFields = true, bound = null, at, message) },
            failed = { countNoRoom(noRoomInForce[0], noRoomCell(severityIn(levels, level))) },
        )
    }

    /** Whether an entry of [tag] at [level] is built: when it is held, or some sink takes it. */
    internal fun takes(
        tag: String,
        level: LogLevel,
    ): Boolean = level != LogLevel.OFF && (isHolding || level.severity >= inForce.levelsOf(tag).lowest)

    /**
     * Logs an entry. Throws where it could not even begin, for want of stack or memory; the function the app calls then
     * counts it with [countNoRoom] for every sink that takes its level for some tag. Without [copyFields] nothing
     * changes [fields] any more, so the entry takes the map as it is, after [bound]'s.
     */
    // Apart from the rest, whose size would keep the JVM from inlining this check into a call no sink takes. After a
    // change here run the benchmark filteredCall of :logger-benchmark.
    internal fun logEntry(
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
        val isHeld = isHolding
        val current = inForce
        val severity = level.severity
        if (!isHeld && severity < current.lowest) return
        logOrCount(current, severity, tag, level, throwable, error, fields, copyFields, bound, at, message)
    }

    /** Logs an entry that some sink may take, and counts it as lost for each sink that a failure keeps it from. */
    private fun logOrCount(
        current: Delivery,
        severity: Int,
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
        var counted: IntArray? = null
        var row = 0
        var begun: Sent? = null
        orWithoutRoom(
            call = {
                val writer = currentWriter
                val levels = current.levelsOf(tag)
                if (!isHolding && severity < levels.lowest) return
                row = levels.noRoomRow(severity, current.placeOf(writer))
                counted = current.noRoom.cells
                val sent = Sent(writer)
                begun = sent
                buildAndSend(tag, level, throwable, error, fields, copyFields, bound, at ?: now(), sent, message)
            },
            // The stack or the memory is full, which must not end the app. The entry counts for the sinks of the config
            // in force, unless it went to others already.
            failed = {
                val sent = begun
                if (sent != null) sent.noteLostWake()
                val known = sent?.cells
                val ofTag = counted
                when {
                    sent?.next == SENT_TO_ALL -> Unit
                    sent != null && known != null -> countNoRoom(known, sent.row + sent.next)
                    ofTag != null && inForce === current -> countNoRoom(ofTag, row)
                    else -> countNoRoom(noRoomInForce[0], noRoomCell(severity))
                }
            },
        )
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
        val kept = bound?.with(own, onThrow = { e -> reports += entryThrew("fields", tag, e) }) ?: own
        var waits: WaitsForRoom? = null
        reports.forEach { report ->
            val ofReport = Sent(sent.writer)
            waits = ofReport.notingLostWake { holdOrOffer(report, waits, ofReport) }
        }
        val entry = LogEntry(time, tag, level, text, kept.withTextKeys(), throwable, error)
        waits = holdOrOffer(entry, waits, sent)
        waits?.await(sent)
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
        val report = throwReport(message, thrown, sink, failed)
        val sent = Sent(from)
        val _ = sent.notingLostWake { holdOrOffer(report, waits = null, sent)?.await(sent) }
    }

    /** [throwReport] for the [part] of an entry that threw [thrown]. */
    private fun entryThrew(part: String, tag: String, thrown: Throwable): LogEntry =
        throwReport("the $part of an entry tagged \"$tag\" threw", thrown)

    /** Reports [message] with [thrown]'s stack trace to standard error, and returns the entry that says so. */
    private fun throwReport(
        message: String,
        thrown: Throwable,
        sink: InstalledSink? = null,
        failed: SinkError? = null,
    ): LogEntry {
        reporter.report("$message\n${thrown.stackTraceOrPlaceholder()}") { text ->
            if (sink != null && failed != null) {
                LoggerReport.SinkFailed(sink.name, failed, text)
            } else {
                LoggerReport.Threw(sink?.name, thrown, text)
            }
        }
        return internalEntry(LogLevel.ERROR, message, throwable = thrown)
    }

    /** Runs [report] on a thread of the logger's, for a caller that must not wait for it. */
    internal fun reportLater(report: () -> Unit) {
        val _ = scope.launch { report() }
    }

    /** Reports [thrown] in a task of its own: a task that cannot start fails on the thread of whoever launched it. */
    private fun taskFailed(context: CoroutineContext, thrown: Throwable) {
        // The dispatcher of reports alone. What one of them fails with can be told nowhere.
        if (context[ContinuationInterceptor] === scope.coroutineContext[ContinuationInterceptor]) return
        try {
            reportLater {
                reporter.report("a task of the logger failed\n${thrown.stackTraceOrPlaceholder()}") { text ->
                    LoggerReport.Threw(sink = null, thrown, text)
                }
            }
        } catch (_: Throwable) {
            // As above.
        }
    }

    /** Holds [entry] during a hold, or else [offer]s it. */
    private fun holdOrOffer(entry: LogEntry, waits: WaitsForRoom?, sent: Sent): WaitsForRoom? {
        if (isHolding && hold(entry, sent)) return waits
        if (isAnyBehind) catchUp()
        return offer(entry, waits, sent)
    }

    /**
     * Offers [entry] to every sink that takes it except the one whose write logged it. Returns the full queues it now
     * waits for, with those in [waits]; null for none. The caller waits once it has offered everything, so no sink is
     * held up by another's full queue.
     *
     * @param sent knows that sink, and notes how far this got, for a caller that finds it ended halfway.
     */
    private fun offer(
        entry: LogEntry,
        waits: WaitsForRoom?,
        sent: Sent,
        mayWait: Boolean = true,
    ): WaitsForRoom? {
        while (true) {
            val current = inForce
            val missedExits = current.missedExits
            current.enter()
            try {
                // A config change in between replaced the list this call joined, and may already have ended it.
                if (inForce !== current) continue
                var all = waits
                val levels = current.levelsOf(entry.tag)
                val severity = entry.level.severity
                sent.startWith(current.noRoom.cells, levels.noRoomRow(severity, current.placeOf(sent.writer)))
                current.forEachTaking(severity, levels) { index, sink ->
                    if (sink !== sent.writer) {
                        sent.next = index
                        if (sent.firstTaker > index) sent.firstTaker = index
                        val isBehindOwn = all?.isWaitingFor(sink.runner) == true
                        val waiting = sink.runner.offer(entry, isBehindOwn, mayWait, sent)
                        sent.next = index + 1
                        if (waiting != null) all = (all ?: WaitsForRoom()).also { it.add(sink.runner, waiting, sent) }
                    }
                }
                sent.next = SENT_TO_ALL
                return all
            } finally {
                orWithoutRoom(call = { current.exit() }, failed = { missedExits[0] = missedExits[0] + 1 })
            }
        }
    }

    /** Holds [entry] for every sink but the one that logged it, unless the hold ended meanwhile. */
    internal fun hold(entry: LogEntry, sent: Sent): Boolean {
        val hasDropped = lock.withLock {
            if (!isHolding) return false
            val isFull = heldCount == MAX_HELD
            val fromThisHold = droppedFromThisHold + (if (isFull) 1 else 0)
            val fromHolds = droppedFromHolds + (if (isFull) 1 else 0)
            val added = Held(entry, sent.writer)
            // Plain fields from here on, as nothing may fail once one of them has changed.
            val last = lastHeld
            if (last == null) firstHeld = added else last.next = added
            lastHeld = added
            if (isFull) firstHeld = firstHeld?.next else heldCount++
            droppedFromThisHold = fromThisHold
            droppedFromHolds = fromHolds
            sent.next = SENT_TO_ALL
            isFull
        }
        if (hasDropped) showHeldDropped()
        return true
    }

    private fun showHeldDropped() = publishedHeldDropped.update { lock.withLock { droppedFromHolds } }

    private fun endHold() {
        lock.withLock {
            if (!isHolding) return
            val none = 0L
            val dropped = droppedFromThisHold
            if (dropped > none) {
                val message = "dropped the $dropped oldest held entries: more than $MAX_HELD were held"
                replay(Held(internalEntry(LogLevel.WARN, message), writer = null))
                droppedFromThisHold = none
            }
            // One by one, so where this breaks off the next flush or close goes on from there.
            while (true) {
                val first = firstHeld ?: break
                replay(first)
                firstHeld = first.next
                heldCount--
            }
            lastHeld = null
            isHolding = false
        }
        // Again, as the call that dropped the last one may have had no room for it.
        showHeldDropped()
    }

    /** [offer]s a held entry under [lock], where no call waits for room. Throws where no sink got it. */
    private fun replay(held: Held) {
        val sent = Sent(held.writer)
        sent.offerHeld { val _ = offer(held.entry, waits = null, sent, mayWait = false) }
    }

    private class Held(val entry: LogEntry, val writer: InstalledSink?) {
        /** The one held right after it. */
        var next: Held? = null
    }

    /** What a config change does with one sink of the new list. */
    private sealed interface Plan {
        val name: String
    }

    /** A sink in both lists, which keeps its handle. */
    private class Kept(val installed: InstalledSink) : Plan {
        override val name: String
            get() = installed.name
    }

    /** A new sink's properties, read once and checked. */
    private class Settings(
        val sink: LogSink,
        override val name: String,
        val onFailure: SinkFailure,
        val capacity: Int,
        val drop: DropPolicy,
        val batch: Int,
        val gather: Duration,
        val sendTimeout: Duration,
    ) : Plan {
        fun install(
            configured: ConfiguredSink,
            owner: Logger,
            scope: CoroutineScope,
            terms: SinkTerms,
        ) = InstalledSink(configured, owner, name, onFailure, capacity, drop, batch, gather, sendTimeout, scope, terms)
    }

    private fun settingsOf(sink: LogSink): Result<Settings, ConfigError> {
        val name = sink.name
        val batch = reading(name, "batch") {
            when (sink) {
                is SuspendingSink -> sink.batch
                is BatchSink -> MAX_BATCH
                else -> 1
            }
        }.getOrElse { return Err(it) }
        val gather = reading(name, "gather") { (sink as? SuspendingSink)?.gather ?: Duration.ZERO }
            .getOrElse { return Err(it) }
        val sendTimeout = reading(name, "timeout") { (sink as? SuspendingSink)?.timeout ?: Duration.ZERO }
            .getOrElse { return Err(it) }
        val settings = Settings(sink, name, sink.onFailure, sink.capacity, sink.drop, batch, gather, sendTimeout)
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

    /** What [read] gives, the property [what] of the sink [name], whose code is the app's. */
    private inline fun <T : Any> reading(name: String, what: String, read: () -> T): Result<T, ConfigError> =
        orWithoutRoom(
            call = { Ok(read()) },
            failed = { thrown ->
                if (thrown.isNoRoom) throw thrown
                Err(ConfigError.Invalid(name, "its $what threw ${thrown.className}"))
            },
        )
}

/**
 * What a logger gives a sink as it is added.
 *
 * @param retireTimeout how long it may still write once it is removed.
 * @param dropReportQuiet how long it must have dropped nothing before its next drop is reported again.
 * @param dispatchers makes what its worker and its deadlines run on.
 */
internal class SinkTerms(
    val retireTimeout: Duration = 5.seconds,
    val dropReportQuiet: Duration = 1.minutes,
    val dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
)

/**
 * The process-wide logger, starting with one [PlatformSink]. Change its sinks with [Logger.configure].
 *
 * Use it once as your program starts, such as to configure it. Its first use throws when the stack or the memory is
 * full, and on the JVM a class that first loads just then can stay broken until the process ends.
 */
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
    val made = Logger()
    val _ = MakingLog.made.compareAndSet(null, made)
    hasMadeLog = true
    return MakingLog.made.load() ?: made
}

/** Apart from the file, which a failure to load this would break for good. */
internal object MakingLog {
    val made = AtomicReference<Logger?>(null)
}

internal val SinkFailure.backoff: Duration
    get() = when (this) {
        is SinkFailure.Drop -> backoff
        is SinkFailure.Retry -> backoff
    }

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

/** When a call that waits this long, or not at all where it is negative, stops waiting. */
private fun Duration.fromNow(): TimeSource.Monotonic.ValueTimeMark =
    TimeSource.Monotonic.markNow() + coerceAtLeast(Duration.ZERO)
