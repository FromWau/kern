package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.ResultError
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/** Records what a [SinkRunner] tells its logger. [onInside] runs as code of the app's is about to. */
internal class HostRecorder(
    private val onStep: () -> Unit = {},
    private val onInside: () -> Unit = {},
) : SinkHost {
    private val told = atomic(emptyList<String>())
    private val depth = atomic(0)
    private val steps = atomic(0)
    private val dropsTold = atomic(0)

    /** How often it was told that the queue dropped entries. */
    val timesDropped: Int
        get() = dropsTold.value

    /** Everything told, in order, but for writes that went well. */
    val events: List<String>
        get() = told.value

    /** Whether some thread is inside the sink. */
    val isInside: Boolean
        get() = depth.value > 0

    override fun <T> inside(call: () -> T): T {
        onInside()
        val _ = depth.incrementAndGet()
        try {
            return call()
        } finally {
            val _ = depth.decrementAndGet()
        }
    }

    /** Whether some thread runs a step in which a flush or close is refused. */
    val isStepping: Boolean
        get() = steps.value > 0

    override fun <T> stepping(step: () -> T): T {
        onStep()
        val _ = steps.incrementAndGet()
        try {
            return step()
        } finally {
            val _ = steps.decrementAndGet()
        }
    }

    override fun wrote() = Unit

    override fun failed(error: SinkError, thrown: Throwable?) =
        tell(if (thrown == null) "failed: $error" else "threw: ${thrown.message}")

    override fun rejected(error: SinkError.Rejected) = tell("rejected: $error")

    override fun lost(loss: LossReport) = tell("lost: ${loss.says}")

    override fun dropped() {
        val _ = dropsTold.incrementAndGet()
    }

    override fun threw(message: String, thrown: Throwable) = tell("$message: ${thrown.message}")

    override fun ended() = tell("ended")

    private fun tell(event: String) = told.update { it + event }
}

/**
 * One [SinkRunner] with a logger that only records, and a scope that keeps what its coroutines died of.
 *
 * @param context what the coroutines run in, given what they would run in.
 */
internal class RunnerUnderTest(
    sink: LogSink,
    transform: ((LogEntry) -> LogEntry?)? = null,
    val host: HostRecorder = HostRecorder(),
    context: (CoroutineContext) -> CoroutineContext = { it },
    dispatchers: () -> CoroutineDispatcher = ::sinkDispatcher,
) {
    private val uncaught = atomic(emptyList<Throwable>())

    /** What ended a coroutine of the runner. */
    val failures: List<Throwable>
        get() = uncaught.value

    private val scope = CoroutineScope(
        context(
            SupervisorJob() + sinkDispatcher() +
                CoroutineExceptionHandler { _, thrown -> uncaught.update { it + thrown } },
        ),
    )

    val runner = SinkRunner(
        ConfiguredSink(sink, allLevels, transform),
        sink.name,
        sink.onFailure,
        sink.capacity,
        sink.drop,
        batch = if (sink is SuspendingSink) sink.batch else if (sink is BatchSink) MAX_BATCH else 1,
        gather = (sink as? SuspendingSink)?.gather ?: Duration.ZERO,
        host,
        scope,
        dispatchers = dispatchers,
    )

    val health: SinkHealth
        get() = runner.health.value

    fun log(vararg messages: String, level: LogLevel = LogLevel.INFO) =
        messages.forEach { val _ = runner.offer(testEntry(it, level)) }

    suspend fun flush(timeout: Duration = 5.seconds): FlushEnd = checkNotNull(runner.flush(within(timeout))?.await())

    suspend fun close(timeout: Duration = 5.seconds): EmptyResult<SinkError> =
        checkNotNull(runner.close(within(timeout))?.await())

    fun remove(timeout: Duration = 5.seconds) = runner.remove(within(timeout))
}

internal fun within(timeout: Duration): TimeSource.Monotonic.ValueTimeMark = TimeSource.Monotonic.markNow() + timeout

internal fun testEntry(message: String, level: LogLevel = LogLevel.INFO) = LogEntry(testTime, "app", level, message)

internal val testTime: Instant = Instant.fromEpochSeconds(1_000)

/** Longer than any test runs. */
internal val never: Duration = 3_600.seconds

/** Shorter than any wait a test of a deadline makes, and long enough for a thread to get its turn. */
internal val moment: Duration = 50.milliseconds

/** How many entries this warning of the logger's stands for; null for one without a number and any other entry. */
internal val LogEntry.warnsOf: Long?
    get() = if (tag == INTERNAL_TAG) fields[DROPPED_FIELD] as? Long else null

/** Whether it is a warning of the logger's that says that log calls had no room. */
internal val LogEntry.warnsOfNoRoom: Boolean
    get() = tag == INTERNAL_TAG && fields[NO_ROOM_FIELD] == true

private val LogEntry.isWarning: Boolean
    get() = warnsOf != null || warnsOfNoRoom

/** Without the warnings, which come at a moment of their own when entries are lost meanwhile. */
internal val List<LogEntry>.logged: List<LogEntry>
    get() = filter { !it.isWarning }

/** The messages, with a warning as the number of entries it stands for, and whether there may be more. */
internal val List<LogEntry>.shown: List<String>
    get() = map { entry ->
        val count = entry.warnsOf
        when {
            !entry.isWarning -> entry.message
            count == null -> "warning without a number"
            entry.warnsOfNoRoom -> "warning of $count or more"
            else -> "warning of $count"
        }
    }

/**
 * Whether every one of [logged] entries was written or is one of those this has as lost, and none is both, where
 * [written] were written. Fewer are right only where this says that there may be more.
 */
internal fun SinkHealth.accountsFor(logged: Int, written: Int): Boolean {
    val known = written + (dropped ?: 0L)
    return known == logged.toLong() || hadNoRoom && known < logged
}

/** Why a sink of these tests rejects an entry. */
internal data object NotTaken : ResultError
