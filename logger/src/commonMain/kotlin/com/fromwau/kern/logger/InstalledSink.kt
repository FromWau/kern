@file:OptIn(ExperimentalAtomicApi::class, InternalKernApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.terminal.Stream
import com.fromwau.kern.terminal.WriteError
import com.fromwau.kern.text.InternalKernApi
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * How much longer than its own timeout a call of a removed [SuspendingSink] may run: its cancelling must come first, on
 * a slow machine too.
 */
private val CANCEL_GRACE: Duration = 1.seconds

/**
 * A [LogSink] in a [Logger]'s config, as [Logger.sinks] lists it: the settings it has there, its health, and
 * the handle to close it. It lives as long as its sink stays in the config. Once [Logger.configure] removed that, the
 * handle still shows its [state], [health] and [queued], and [close] is refused.
 */
public class InstalledSink internal constructor(
    configured: ConfiguredSink,
    internal val owner: Logger,
    /** The sink's name, read once when it was configured. */
    public val name: String,
    onFailure: SinkFailure,
    capacity: Int,
    drop: DropPolicy,
    batch: Int,
    gather: Duration,
    private val sendTimeout: Duration,
    scope: CoroutineScope,
    internal val terms: SinkTerms,
) {
    /** The sink as it was configured. */
    public val sink: LogSink = configured.sink

    /** Does all the work. */
    @JvmField
    internal val runner: SinkRunner =
        SinkRunner(configured, name, onFailure, capacity, drop, batch, gather, Host(), scope, terms.dispatchers)

    // Not asked of the runner, which hears of a removal only once no log call under way sends to the sink any more.
    private val isRemoved = AtomicBoolean(false)
    private val nodeLines = NodeLines()

    // Made ahead, as there is no memory for it when it is needed.
    private val noRoomToClose: EmptyResult<CloseError> = Err(CloseError.NoRoom)
    private val publishedConfig = MutableStateFlow(configured.config)

    /**
     * Whether the sink is in its logger's config, removed and still writing what it had queued, closed for good, or
     * abandoned because, once removed, it was not done in time. To wait until a sink you removed is done:
     *
     * ```kotlin
     * old.state.first { it is SinkState.Done }
     * ```
     *
     * To delete what the sink wrote, wait for Closed alone: an Abandoned sink may still be inside its call.
     *
     * A collector that is resumed in place, as on `Dispatchers.Unconfined`, runs on the thread that makes the change,
     * the sink's own worker included, so it must not block. A flush or close it asks for there is refused.
     */
    public val state: StateFlow<SinkState>
        get() = runner.state

    /** The settings the sink has in its logger's config, or had when it was removed. */
    public val config: StateFlow<SinkConfig> = publishedConfig

    /**
     * What the sink has dropped and failed on. Quiet while every write succeeds. Entries a full queue drops show here
     * once the sink's worker takes its next entry, a flush or close starts, or you read this property. For a collector
     * that is resumed in place see [state].
     */
    public val health: StateFlow<SinkHealth>
        get() = runner.health

    /**
     * How many entries are waiting for the sink right now, those it is writing included: up to the sink's capacity
     * plus one, or plus what it is given at once: 256 for a `FileSink`, its own `batch` for a [SuspendingSink].
     */
    public val queued: Int
        get() = runner.queued

    /**
     * How long the call into the sink that is running now has taken, a write, a send, its [ConfiguredSink.transform] or
     * its close; null while none runs, as in the backoff before a retry. A sink that hangs fails no write, so this is
     * where it shows: a value that goes on growing. Read it as often as you like, as no log call pays for it. Null once
     * [state] is [SinkState.Done], though the call of an abandoned sink may still hang.
     */
    public val busyFor: Duration?
        get() = runner.busyFor

    /**
     * Waits up to [timeout] for the entries already queued to be written, then closes the sink, releasing what it
     * holds open. A sink waiting out a [SinkFailure.Retry] backoff tries again at once. The sink stays configured
     * and its [state] does not change: the next entry is written as usual, reopening what it needs. Until then it stays
     * closed: a further close returns the same result without calling the sink's own [LogSink.close] again, and one
     * that comes while the sink is closing waits for that.
     *
     * A write that fails under [SinkFailure.Retry] while close waits is tried again after the sink's backoff, until
     * it is written or the time runs out. Then the entries still queued are dropped, counted in [SinkHealth.dropped],
     * and the sink is closed anyway, once a write still running returns. Under [SinkFailure.Drop] a failed write
     * loses its entry as usual and close goes on waiting for the rest.
     *
     * The sink is closed on its own worker, so this returns by its timeout, or at most a second after it, whatever the
     * sink does in its write or close. On an interrupted thread it waits as usual, and the thread keeps its interrupt.
     *
     * Called from inside a sink's own write, close or transform it closes nothing and returns
     * [CloseError.CalledFromSink] at once. On JS and Wasm, where a thread cannot wait, it writes the queued entries
     * itself, as [Logger.close] does there.
     *
     * With no time, such as `close(Duration.ZERO)`, it drops what is queued before it returns and starts no write of
     * it. Only a write already under way goes on, and the warning that says how many were dropped may still be
     * written.
     *
     * On Node.js on Linux and macOS, Node may still hold console lines of this sink for a pipe when this returns, and a
     * call to `process.exit()` then loses them. This cannot wait for that and counts them as written: end with
     * [Logger.awaitClosed], or let `main` return instead.
     *
     * @return `Ok` only when the sink wrote everything queued before the call, never lost an entry since it was
     *   added, and closed cleanly. Otherwise [CloseError.Failed] with this sink's errors under its name, as
     *   [Logger.close] reports them: [SinkError.TimedOut] with every entry not yet written, a write still running
     *   included, the error the sink's own close returned or threw, or [SinkError.ClosedAlready] once
     *   [Logger.configure] removed the sink. Then [SinkError.Lost] with how many entries it lost since it was added.
     *   Or [CloseError.CalledFromSink] or [CloseError.NoRoom].
     */
    public fun close(timeout: Duration): EmptyResult<CloseError> = orWithoutRoom(
        call = {
            owner.closing {
                owner.catchUpIfBehind()
                val result = if (isRemoved.load()) {
                    Err(SinkError.ClosedAlready)
                } else {
                    runner.close(TimeSource.Monotonic.markNow() + timeout.coerceAtLeast(Duration.ZERO))?.block()
                }
                if (result == null) noRoomToClose else closeResult(listOf(closeErrors(result)))
            }
        },
        failed = { noRoomToClose },
    )

    /** [close] for up to five seconds. */
    // A function of its own, as the default of a parameter is worked out before a full stack can be caught.
    public fun close(): EmptyResult<CloseError> =
        orWithoutRoom(call = { close(5.seconds) }, failed = { noRoomToClose })

    override fun toString(): String = "InstalledSink(name=$name, state=${runner.stateNow}, queued=$queued)"

    /** What a close that ended with [result] says of this sink, with how many of its lines Node.js still holds. */
    internal fun closeErrors(result: EmptyResult<SinkError>, heldByNode: Int = 0): Named<List<SinkError>> = Named(
        name,
        listOfNotNull(
            SinkError.TimedOut(heldByNode).takeIf { heldByNode > 0 },
            result.errorOrNull(),
            loss(),
        ),
    )

    /** All this sink lost so far; null for nothing. */
    internal fun loss(): SinkError.Lost? {
        val health = runner.healthNow
        return if (health.dropped == 0L) null else SinkError.Lost(health.dropped, health.lastError)
    }

    /** Has [config] show the settings the runner has now. */
    internal fun showConfig() = publishedConfig.update { runner.config }

    /** Refuses what is asked of this handle from now on. [remove] follows. */
    internal fun markRemoved() = isRemoved.store(true)

    /** Has the sink write what it holds and close for good, in the time its [terms] give it since [removed]. */
    internal fun remove(removed: TimeSource.Monotonic.ValueTimeMark) {
        val timeout = terms.retireTimeout
        val limit = if (sink is SuspendingSink) maxOf(timeout, sendTimeout + CANCEL_GRACE) else timeout
        runner.remove(removed + limit)
    }

    /** Whether this handle makes no call into [sink] any more, and none will come of a line that Node.js holds. */
    internal val isOver: Boolean
        get() = runner.isOver && heldByNode == 0

    /** How many lines of this sink Node.js has taken but not written yet: none on any other platform. */
    internal val heldByNode: Int
        get() = nodeLines.held

    internal fun beginNodeWaits(): List<NodeLines.Wait> = nodeLines.beginWaits()

    /**
     * To call from the write that gave the line of [entry] to Node.js for [stream]. [ask] has Node.js call back once
     * it wrote that line, or with why it could not, and returns false where it cannot be asked.
     */
    internal fun givenToNode(
        entry: LogEntry,
        stream: Stream,
        ask: (answer: (WriteError?) -> Unit) -> Boolean,
    ) {
        val lines = nodeLines.of(stream)
        lines.take()
        val isAsked = ask { error ->
            // Node.js would end the program with what this throws.
            try {
                if (error != null) lostByNode(entry, SinkError.Dropped(error))
            } catch (_: Throwable) {
                // No room to count or report it.
            } finally {
                lines.answer()
            }
        }
        if (!isAsked) lines.answer()
    }

    private fun lostByNode(entry: LogEntry, error: SinkError) {
        runner.lostAfterWrite(entry, error)
        if (owner.reporter.isFirstDrop(name)) {
            owner.reporter.lost(
                name,
                LossReport(LoggerReport.Loss.NotWritten(error), "lost lines it had taken: ${printed(error)}"),
            )
        }
    }

    /** Reports what [what] threw while this sink rendered an entry, unless this sink reported the same before. */
    internal fun renderingThrew(what: String, thrown: Throwable) =
        runner.threw(ThrowSource.RENDERING, "sink \"$name\" could not render $what", thrown, key = what)

    /** Counts [count] entries logged between [from] and [to] that the sink took and then lost by itself. */
    internal fun lostBySink(count: Long, from: Instant, to: Instant) = runner.lostBySink(count, from, to)

    /** Tells the logger's [Reporter] what the runner says. */
    private inner class Host : SinkHost {
        override fun <T> inside(call: () -> T): T = stepping {
            val before = currentWriter
            currentWriter = this@InstalledSink
            try {
                call()
            } finally {
                currentWriter = before
            }
        }

        override fun <T> stepping(step: () -> T): T {
            val before = steppingSink
            steppingSink = this@InstalledSink
            try {
                return step()
            } finally {
                steppingSink = before
            }
        }

        override fun wrote() = owner.reporter.wrote(name, terms.dropReportQuiet)

        override fun failed(error: SinkError, thrown: Throwable?) = reporting {
            if (!owner.reporter.isFirstFailure(name)) return@reporting
            if (thrown == null) {
                owner.reporter.report("sink \"$name\" failed: ${printed(error)}") {
                    LoggerReport.SinkFailed(name, error, it)
                }
            } else {
                owner.reportThrow("sink \"$name\" threw", thrown, from = this@InstalledSink, failed = error)
            }
        }

        override fun rejected(error: SinkError.Rejected) = reporting {
            if (!owner.reporter.isFirstRejection(name)) return@reporting
            owner.reporter.report("sink \"$name\" rejects entries: ${printed(error)}") {
                LoggerReport.SinkFailed(name, error, it)
            }
        }

        override fun lost(loss: LossReport) = reporting {
            // What a sink lost until it is gone is told in any case, as nothing else tells of it any more.
            val isLast = loss.loss is LoggerReport.Loss.Removed || loss.loss is LoggerReport.Loss.Abandoned
            if (!owner.reporter.isFirstDrop(name) && !isLast) return@reporting
            // A full queue is met by a log call, which must not wait for standard error.
            if (loss.loss is LoggerReport.Loss.QueueFull) {
                owner.reportLater { reporting { owner.reporter.lost(name, loss) } }
            } else {
                owner.reporter.lost(name, loss)
            }
        }

        override fun dropped() = reporting { owner.reporter.dropsOn(name) }

        override fun threw(message: String, thrown: Throwable) = reporting {
            owner.reportThrow(message, thrown, from = this@InstalledSink)
        }

        override fun ended() = owner.forgetOver()

        /** [report] for a runner that nothing may be thrown at, as where the heap has no room for the text. */
        private fun reporting(report: () -> Unit) = stepping {
            try {
                report()
            } catch (_: Throwable) {
                // The counters have it.
            }
        }
    }
}

/** What [error] says, which is code of the app's. */
private fun printed(error: SinkError): String = try {
    "$error"
} catch (e: Throwable) {
    "<error threw ${e.className}>"
}
