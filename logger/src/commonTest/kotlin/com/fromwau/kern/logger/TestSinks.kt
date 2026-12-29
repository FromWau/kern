package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.eventually
import com.fromwau.kern.test.support.realDelay
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.atomicfu.locks.reentrantLock
import kotlinx.atomicfu.locks.withLock
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Records every entry it is handed. [failWith] decides per attempt whether the write fails instead; [onWrite] runs
 * first, on the sink's worker, and [onClose] on each close.
 */
internal class Recorder(
    override val name: String = "recorder",
    override val onFailure: SinkFailure = SinkFailure.Drop(),
    override val capacity: Int = 10_000,
    override val drop: DropPolicy = DropPolicy.LeastSevere,
    private val failWith: (attempt: Int, entry: LogEntry) -> SinkError? = { _, _ -> null },
    private val onWrite: (LogEntry) -> Unit = {},
    private val onClose: () -> Unit = {},
) : LogSink {
    private val lock = reentrantLock()
    private val recorded = mutableListOf<LogEntry>()
    private var attemptCount = 0
    private var closeCount = 0
    private var writesAfterCloseCount = 0

    val entries: List<LogEntry>
        get() = lock.withLock { recorded.toList() }

    val messages: List<String>
        get() = entries.map { it.message }

    /** Writes begun, counted before the entry is recorded: to read what a write put in, wait on [entries] instead. */
    val attempts: Int
        get() = lock.withLock { attemptCount }

    val closes: Int
        get() = lock.withLock { closeCount }

    /** Writes the sink was handed after its first close. */
    val writesAfterClose: Int
        get() = lock.withLock { writesAfterCloseCount }

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> {
        val attempt = lock.withLock {
            if (closeCount > 0) writesAfterCloseCount++
            ++attemptCount
        }
        onWrite(entry)
        failWith(attempt, entry)?.let { return Err(it) }
        lock.withLock { recorded += entry }
        return Ok(Unit)
    }

    override fun close(): EmptyResult<SinkError> {
        lock.withLock { closeCount++ }
        onClose()
        return Ok(Unit)
    }
}

internal val TestSink.messages: List<String>
    get() = received.map { it.message }

/**
 * Records every batch it is handed whole. [failWith] decides per call whether the batch fails instead; [onBatch] runs
 * first, on the sink's worker, [onGivenUp] before each list given up is recorded, and [onClose] on each close.
 */
internal class BatchRecorder(
    override val name: String = "batches",
    override val onFailure: SinkFailure = SinkFailure.Drop(),
    override val capacity: Int = 10_000,
    private val failWith: (call: Int, batch: List<LogEntry>) -> SinkError? = { _, _ -> null },
    private val onBatch: (List<LogEntry>) -> Unit = {},
    private val onGivenUp: (List<LogEntry>) -> Unit = {},
    private val onClose: () -> Unit = {},
) : BatchSink {
    private val lock = reentrantLock()
    private val recorded = mutableListOf<List<LogEntry>>()
    private val gaveUp = mutableListOf<List<LogEntry>>()
    private var callCount = 0
    private var closeCount = 0

    /** Every batch written, in order, the gap entries included. */
    val batches: List<List<LogEntry>>
        get() = lock.withLock { recorded.toList() }

    /** Calls begun, counted before the batch is recorded: to read what a call wrote, wait on [batches] instead. */
    val calls: Int
        get() = lock.withLock { callCount }

    val closes: Int
        get() = lock.withLock { closeCount }

    /** Every list of entries the worker said it gave up on, in order. */
    val givenUp: List<List<LogEntry>>
        get() = lock.withLock { gaveUp.toList() }

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = writeBatch(listOf(entry), config)

    override fun writeBatch(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> {
        val call = lock.withLock { ++callCount }
        onBatch(entries)
        failWith(call, entries)?.let { return Err(it) }
        lock.withLock { recorded += entries.toList() }
        return Ok(Unit)
    }

    override fun givenUp(entries: List<LogEntry>) {
        onGivenUp(entries)
        lock.withLock { gaveUp += entries.toList() }
    }

    override fun close(): EmptyResult<SinkError> {
        lock.withLock { closeCount++ }
        onClose()
        return Ok(Unit)
    }
}

/** Fails or loses what is dispatched while told to, as a full stack or heap does. */
internal class FailingDispatcher(private val isFailing: () -> Boolean, private val fail: () -> Unit) :
    CoroutineDispatcher() {
    private val behind = sinkDispatcher()

    override fun dispatch(context: CoroutineContext, block: Runnable) =
        if (isFailing()) fail() else behind.dispatch(context, block)
}

private val termsLock = reentrantLock()

// What the sinks of each testLogger get, as Logger has no constructor that takes it. Changed in place, as a copy for
// each logger takes longer with every one made before it.
private val termsOf = mutableMapOf<Logger, SinkTerms>()

/** [Logger.configure] that gives the sinks it adds what [testLogger] was asked for. */
internal fun Logger.configureHere(transform: (LoggerConfig) -> LoggerConfig): Result<Unit, ConfigError> =
    configureOn(termsLock.withLock { termsOf[this] } ?: SinkTerms(), transform)

/**
 * A logger with no sink, reporting its own failures into [reports] rather than standard error, for as long as its
 * config keeps the onReport it has. A removed sink that keeps failing gives up after [retireTimeout], so one left
 * retrying cannot keep a Node.js test run alive for long.
 */
internal fun testLogger(
    reports: MutableList<String> = Reports(),
    retireTimeout: Duration = 500.milliseconds,
    dropReportQuiet: Duration = 1.minutes,
    dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
): Logger = Logger().also { logger ->
    termsLock.withLock { termsOf[logger] = SinkTerms(retireTimeout, dropReportQuiet, dispatchers) }
    // Sinks fail on their own workers, so two reports can arrive at once.
    val lock = reentrantLock()
    val initial = logger.sinks.value
    logger.configure {
        LoggerConfig(emptyList(), onReport = { report -> lock.withLock { reports += report.text } })
    }.assertSuccess()
    // A close that finds a removed sink still being closed by its worker reports it TimedOut(0), as any slow close.
    // JS and Wasm cannot block here and need not: on their one thread no close is ever found half done.
    val _ = runBlockingOrNull {
        withTimeoutOrNull(5.seconds) { initial.forEach { sink -> sink.state.first { it == SinkState.Done.Closed } } }
    }
}

/** Removes every sink; each drains and closes on its own worker. */
internal fun Logger.removeAll() {
    val _ = configureHere { it.copy(sinks = emptyList()) }
}

/** Adds [sink] with [config] and [transform] at the end of the configured list and returns its handle. */
internal fun Logger.addOrFail(
    sink: LogSink,
    config: SinkConfig = allLevels,
    transform: ((LogEntry) -> LogEntry?)? = null,
): InstalledSink {
    configureHere { it.copy(sinks = it.sinks + ConfiguredSink(sink, config, transform)) }.assertSuccess()
    return sinks.value.single { it.sink === sink }
}

/** Makes [sink] the only configured sink, as a reload that builds every sink anew does. */
internal fun Logger.replaceWith(sink: LogSink) {
    configureHere { it.copy(sinks = listOf(ConfiguredSink(sink, allLevels))) }.assertSuccess()
}

/** Removes [sink] from the configured list. */
internal fun Logger.removeOrFail(sink: LogSink) {
    configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== sink }) }
        .assertSuccess()
}

/** Changes the settings [sink] is paired with. */
internal fun Logger.configureOrFail(sink: LogSink, transform: (SinkConfig) -> SinkConfig) {
    configure { config ->
        config.copy(sinks = config.sinks.map { if (it.sink === sink) it.copy(config = transform(it.config)) else it })
    }.assertSuccess()
}

/** What [InstalledSink.close] returns when this sink failed with [errors]. */
internal fun InstalledSink.closeFailed(vararg errors: SinkError): EmptyResult<CloseError> =
    Err(CloseError.Failed(mapOf(name to errors.toList())))

/** What went wrong at each sink, by name, for a close that ran at all. */
internal val CloseError.errors: Map<String, List<SinkError>>
    get() = (this as CloseError.Failed).errors

/** Whether no call into the sink runs, as while its worker waits for an entry or for its next try. */
internal val InstalledSink.isAsleep: Boolean
    get() = busyFor == null

/** Whether the sink was removed and is closed for good or let go of. */
internal val InstalledSink.isDone: Boolean
    get() = state.value is SinkState.Done

/** Waits until nothing is queued and no call into the sink runs, nor follows right after the last. */
internal suspend fun InstalledSink.awaitIdle() {
    eventually { queued == 0 && isAsleep }
    realDelay(20.milliseconds)
    eventually { queued == 0 && isAsleep }
}

/** Waits until a flush or close, just called elsewhere, waits for this. */
internal suspend fun InstalledSink.awaitCaller() = eventually { runner.isWaitedFor }

/** Waits until [calls] entries of log calls, just made elsewhere, wait for room. */
internal suspend fun InstalledSink.awaitLogCall(calls: Int = 1) = eventually { runner.waitingCalls == calls }

/** The settings a test sink gets unless a test says otherwise: every level. */
internal val allLevels = SinkConfig(LogLevel.VERBOSE)

internal val refused: SinkError = SinkError.Dropped(Thrown(IllegalStateException("refused")))

/**
 * Waits until what was logged is written, and with it each failure report that logging caused: a sink failing on its
 * worker queues the report for the others after a flush already took what it waits for, so a second flush waits for it.
 */
internal suspend fun Logger.awaitFlushedWithReports() {
    val _ = awaitFlushed()
    val _ = awaitFlushed()
}

/** A map of fields that cannot be read, as one is that another thread changes meanwhile: each look runs [fail]. */
internal fun unreadableFields(fail: () -> Nothing): Map<String, Any?> = object : AbstractMap<String, Any?>() {
    override val entries: Set<Map.Entry<String, Any?>>
        get() = fail()
}

/** Counts [count] entries as lost by this sink itself, which leaves it a warning to write. */
internal fun InstalledSink.lose(count: Long) {
    val now = now()
    lostBySink(count, now, now)
}
