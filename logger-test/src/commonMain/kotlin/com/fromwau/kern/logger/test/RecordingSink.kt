@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.logger.test

import com.fromwau.kern.logger.BatchSink
import com.fromwau.kern.logger.CheckedSink
import com.fromwau.kern.logger.DropPolicy
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogSink
import com.fromwau.kern.logger.SendTimedOut
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.logger.SuspendingSink
import com.fromwau.kern.logger.Thrown
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.InternalKernApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Wraps a sink of your own to test it through a real [com.fromwau.kern.logger.Logger]: [delegate] does the work,
 * and every entry it is handed is recorded with the settings it got and what it returned.
 *
 * ```kotlin
 * val sink = RecordingSink(RemoteSink(server.url))
 * logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()
 *
 * logger.tag("app").i { "hello" }
 *
 * assertEquals(Ok(Unit), sink.awaitCall().result)
 * ```
 *
 * The name, [onFailure], [capacity] and [drop] are the delegate's, and [close] closes it, so the logger treats the
 * wrapped sink as it treats the delegate. A batching delegate such as `FileSink` or a `SuspendingSink` still gets
 * queued entries several at a time, and each entry of such a write is recorded as a call of its own with the write's
 * result. A write that throws is recorded as `Err(SinkError.Dropped(Thrown(e)))` for each of its entries, and a call
 * of a `SuspendingSink` cancelled because it took too long as `Err(SinkError.Dropped(SendTimedOut(timeout)))`, as the
 * logger reports them. The throw goes on to the logger, which catches it. So that an assertion failing inside the
 * delegate still fails your test, [awaitCall] and [calls] throw an [AssertionError] the call was recorded with instead
 * of handing that call out.
 */
public sealed class RecordingSink : LogSink {
    /** The sink that does the work. */
    public abstract val delegate: LogSink

    private val recorded = Received<Recorded>()

    override val name: String
        get() = delegate.name

    override val onFailure: SinkFailure
        get() = delegate.onFailure

    override val capacity: Int
        get() = delegate.capacity

    override val drop: DropPolicy
        get() = delegate.drop

    /**
     * Each call, once, in the order they were made; a retried entry once per attempt. A call [awaitCall] took is not
     * in it, and one collected here is not handed to [awaitCall]. Collecting it never ends by itself, and throws the
     * [AssertionError] a call's write threw.
     */
    public val calls: Flow<SinkCall> = recorded.flow.map { it.handedOut() }

    /** Every call so far, in order, whether or not [calls] or [awaitCall] took it. */
    public val received: List<SinkCall>
        get() = recorded.snapshot.map { it.call }

    /**
     * The next call not yet taken from [calls] or by this call, waiting up to [timeout] of real time for it, even
     * under `runTest`'s virtual clock. Fails the test, naming the sink and the timeout, when none comes in time, and
     * with the [AssertionError] the call's write threw, when it threw one.
     */
    public suspend fun awaitCall(timeout: Duration = 1.seconds): SinkCall =
        recorded.await(timeout) { "RecordingSink \"$name\" got no call within $timeout" }.handedOut()

    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        record(listOf(entry), config) { delegate.write(entry, config) }

    override fun close(): EmptyResult<SinkError> = delegate.close()

    /** Runs [call] and records each of [entries] with its result, or with its throw as [reportedAs], which goes on. */
    internal inline fun record(
        entries: List<LogEntry>,
        config: SinkConfig,
        reportedAs: (thrown: Throwable) -> ResultError = ::Thrown,
        call: () -> EmptyResult<SinkError>,
    ): EmptyResult<SinkError> {
        val result = try {
            call()
        } catch (e: Throwable) {
            recordAll(entries, config, Err(SinkError.Dropped(reportedAs(e))), assertion = e as? AssertionError)
            throw e
        }
        recordAll(entries, config, result, assertion = null)
        return result
    }

    private fun recordAll(
        entries: List<LogEntry>,
        config: SinkConfig,
        result: EmptyResult<SinkError>,
        assertion: AssertionError?,
    ) {
        entries.forEach { recorded.add(Recorded(SinkCall(it, config, result), assertion)) }
    }

    /** A call, and the assertion failure its write threw, which the test must still see. */
    private class Recorded(val call: SinkCall, val assertion: AssertionError?) {
        fun handedOut(): SinkCall = assertion?.let { throw it } ?: call
    }
}

/**
 * Wraps [delegate] in a [RecordingSink] that the logger treats as it treats [delegate]: one write per entry, or
 * several entries per write for a batching sink such as `FileSink` or a `SuspendingSink`.
 */
public fun RecordingSink(delegate: LogSink): RecordingSink = when (delegate) {
    is BatchSink -> BatchRecordingSink(delegate)
    is SuspendingSink -> SuspendingRecordingSink(delegate)
    else -> EntryRecordingSink(delegate)
}

/** What `configure` refuses this sink for, which a sink that wraps it is refused for too. */
private val LogSink.problem: String? get() = (this as? CheckedSink)?.settingsProblem

private class EntryRecordingSink(override val delegate: LogSink) : RecordingSink(), CheckedSink {
    override val settingsProblem: String?
        get() = delegate.problem
}

private class BatchRecordingSink(override val delegate: BatchSink) : RecordingSink(), BatchSink, CheckedSink {
    override val settingsProblem: String?
        get() = delegate.problem

    override fun writeBatch(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> =
        record(entries.toList(), config) { delegate.writeBatch(entries, config) }

    override fun givenUp(entries: List<LogEntry>) = delegate.givenUp(entries)
}

private class SuspendingRecordingSink(override val delegate: SuspendingSink) : RecordingSink(), SuspendingSink {
    override val batch: Int
        get() = delegate.batch

    override val gather: Duration
        get() = delegate.gather

    override val timeout: Duration
        get() = delegate.timeout

    override val settingsProblem: String?
        get() = delegate.settingsProblem

    // Both supertypes have one, and the logger calls neither for a sink that suspends.
    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        super<RecordingSink>.write(entry, config)

    override suspend fun send(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> {
        val logger = currentCoroutineContext()
        return record(
            entries.toList(),
            config,
            // The logger cancels a send only once its time is up. A timeout before that is one of the send's own.
            reportedAs = { e ->
                if (e is TimeoutCancellationException && !logger.isActive) SendTimedOut(timeout) else Thrown(e)
            },
        ) { delegate.send(entries, config) }
    }
}

/**
 * One entry a [RecordingSink]'s delegate was handed: the [entry] and [config] it was given and the [result] of the
 * write that carried it, or `Err(SinkError.Dropped(Thrown(e)))` when that write threw `e`, and
 * `Err(SinkError.Dropped(SendTimedOut(timeout)))` when it was cancelled because it took too long.
 */
public data class SinkCall(
    val entry: LogEntry,
    val config: SinkConfig,
    val result: EmptyResult<SinkError>,
)
