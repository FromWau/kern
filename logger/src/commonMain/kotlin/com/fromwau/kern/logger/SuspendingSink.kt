package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** A [LogSink] whose worker calls the suspending [send] in place of [write], as [SuspendingSink] the function says. */
@InternalKernApi
public interface SuspendingSink : LogSink {
    /** The most entries one [send] is given. */
    public val batch: Int

    /** How long entries wait for more to be sent with them. */
    public val gather: Duration

    /** How long one [send] may take before it is cancelled. */
    public val timeout: Duration

    override fun refusalOf(configured: LogSink): String? = when {
        configured !is SuspendingSink ->
            "it wraps a SuspendingSink, whose entries would all be lost: give its ConfiguredSink a transform instead"
        batch < 1 -> "a batch must be at least 1 entry, was $batch"
        gather.isNegative() || gather.isInfinite() ->
            "the time to gather a batch must be finite and not negative, was $gather"
        !timeout.isPositive() || timeout.isInfinite() ->
            "the timeout of a call must be finite and positive, was $timeout"
        else -> null
    }

    /**
     * Sends [entries] in order. An error fails them all: the sink's [onFailure] retries or drops them together, and
     * [SinkError.Rejected] drops them all, or those it names.
     */
    public suspend fun send(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError>

    /** Never called by a logger, and fails: a caller that does not suspend cannot wait for [send]. */
    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> =
        Err(SinkError.Dropped(Thrown(UnsupportedOperationException("sink \"$name\" sends only from a logger"))))
}

/**
 * A [LogSink] from a suspending lambda, for a destination across a network. It is given several entries in one call:
 *
 * ```kotlin
 * val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
 *     val response = client.post(url) { setBody(entries.map { it.message }) }
 *     if (response.status.isSuccess()) Ok(Unit) else Err(SinkError.Dropped(UploadError.Refused))
 * }
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(remote)) }
 *     .onError { error -> Log.tag("App").w(error) { "no remote log" } }
 * ```
 *
 * A flush, a close and the sink's removal send what is queued at once, without gathering more. On JS and Wasm
 * [Logger.flush] and [Logger.close] cannot wait for a call that suspends. They start it on your thread, unless one is
 * under way already, and return once it first suspends. Both report what is not sent by then as not yet written, and
 * it still goes out while the program runs. [Logger.awaitFlushed] and [Logger.awaitClosed] wait for it there too.
 *
 * Do not wrap it in a [LogSink] of your own, which cannot suspend: [Logger.configure] refuses one made with `by`, and
 * in any other every write fails. To change its entries, give its [ConfiguredSink] a function.
 *
 * @param name names the sink in [Logger.sinks], in errors and in health; unique within a logger's config.
 * @param onFailure what happens to the entries of a call that fails: dropped by default.
 * @param capacity how many entries may wait for the sink, 10,000 by default.
 * @param drop which entry gives way when the queue is full: the oldest of the least severe by default.
 * @param batch the most entries one call is given, at least 1.
 * @param gather how long an entry waits for more to be sent with it, one second by default. A full batch goes at once.
 *   [Duration.ZERO] sends what is queued as soon as the call before has ended.
 * @param timeout how long one call may take. Then it is cancelled and counts as failed with [SendTimedOut]. The
 *   destination may have taken the entries all the same, so a retry can send them twice. Code that blocks its thread
 *   cannot be cancelled. A removed sink is let go of when one call takes five seconds, or a second longer than this if
 *   that is more.
 * @param send sends the entries it is given, the oldest first, with the sink's current settings. One call at a time, on
 *   the sink's own worker, so it may also block. On JS and Wasm a flush or close may begin it on the thread and stack
 *   of its caller. It is also handed the logger's warnings about entries this sink dropped, whatever its level and
 *   tags. Return an error, or throw, and [onFailure] decides what happens to all of them; [SinkError.Rejected] loses
 *   them all, or those it names, and tries none again. A throw from this block is caught and logged with its stack
 *   trace; the logger never throws. An entry it logs goes to every other sink, never back to this one, unless it is
 *   logged on another dispatcher, as an HTTP client that logs from threads of its own does: give this sink no level for
 *   that client's tag, or each call causes the next.
 */
public fun SuspendingSink(
    name: String,
    onFailure: SinkFailure = SinkFailure.Drop(),
    capacity: Int = 10_000,
    drop: DropPolicy = DropPolicy.LeastSevere,
    batch: Int = 256,
    gather: Duration = 1.seconds,
    timeout: Duration = 10.seconds,
    send: suspend (entries: List<LogEntry>, config: SinkConfig) -> EmptyResult<SinkError>,
): LogSink = SendingSink(name, onFailure, capacity, drop, batch, gather, timeout, send)

/** Why a call of a [SuspendingSink] failed that was cancelled because it took longer than [timeout]. */
public data class SendTimedOut(val timeout: Duration) : ResultError

private class SendingSink(
    override val name: String,
    override val onFailure: SinkFailure,
    override val capacity: Int,
    override val drop: DropPolicy,
    override val batch: Int,
    override val gather: Duration,
    override val timeout: Duration,
    private val sender: suspend (List<LogEntry>, SinkConfig) -> EmptyResult<SinkError>,
) : SuspendingSink {
    override suspend fun send(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError> =
        sender(entries, config)
}
