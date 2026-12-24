package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * A destination for log entries: the platform's console, a file, a crash reporter, an in-app viewer.
 * [Logger.configure] gives each one its own queue and worker, so a slow or failing sink never holds up the code
 * that logs or the other sinks.
 *
 * ```kotlin
 * val crashes = LogSink("crashes") { entry, _ ->
 *     crashReporter.record(entry.message, entry.throwable)
 *     Ok(Unit)
 * }
 * Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(crashes, SinkConfig(level = LogLevel.ERROR))) }
 *     .onError { error -> Log.tag("App").w(error) { "no crash reports" } }
 * ```
 *
 * The properties are read once, when the sink is added to a logger's config, on the thread that calls
 * [Logger.configure], where a throw from one is not caught. Its level and timestamp are the [SinkConfig] of its
 * [ConfiguredSink] in [LoggerConfig.sinks].
 */
public interface LogSink {
    /** Names the sink in [Logger.sinks], in errors and in health. Unique within a logger's config. */
    public val name: String

    /** What happens to an entry [write] fails on. */
    public val onFailure: SinkFailure
        get() = SinkFailure.Drop()

    /** How many entries may wait for this sink. Past that, [drop] decides which gives way. */
    public val capacity: Int
        get() = 10_000

    /** Which entry gives way when the queue is full. */
    public val drop: DropPolicy
        get() = DropPolicy.LeastSevere

    /**
     * Writes one entry. Called one entry at a time and in the order they were logged, mostly on this sink's own
     * worker, never during another write or [close], so it may block. Return an error, or throw, and [onFailure]
     * decides what happens next. An entry logged from inside this call goes to every other sink, never back to this
     * one.
     *
     * A throw from this call is caught and logged with its stack trace; the logger never throws. It is written to
     * standard error and as an error entry to every other sink, once until this sink writes again.
     *
     * @param config the settings the sink has in the logger's config right now; honour its
     *   [SinkConfig.timestamp] when rendering a line.
     */
    public fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError>

    /**
     * Releases what the sink holds open, after its queue has drained or the close timed out. A logger never calls it
     * while it is calling [write]. The next entry after a close is written as usual, so reopen whatever [write]
     * needs.
     *
     * On the JVM, Android and native it runs on the sink's own worker, never on the thread that called
     * [Logger.close], so it must not need that thread. [Logger.close] returns by its timeout even when this hangs, and
     * then reports [SinkError.TimedOut]. On JS and Wasm it runs on the only thread, where nothing can cut it off.
     *
     * An error returned, or a throw, is a failure of the sink like a failed write. A throw from this call is caught
     * and logged with its stack trace; the logger never throws.
     */
    public fun close(): EmptyResult<SinkError> = Ok(Unit)

    /**
     * Why [Logger.configure] must refuse [configured], which is this sink or one that wraps it: the reason of a
     * [ConfigError.Invalid], or null for none. A wrapper made with `by` passes this on, so a sink of kern's can tell
     * that it is wrapped.
     */
    @InternalKernApi
    public fun refusalOf(configured: LogSink): String? = null
}

/**
 * A [LogSink] from a lambda.
 *
 * @param name names the sink in [Logger.sinks], in errors and in health; unique within a logger's config.
 * @param onFailure what happens to an entry [write] fails on: dropped by default.
 * @param capacity how many entries may wait for the sink, 10,000 by default.
 * @param drop which entry gives way when the queue is full: the oldest of the least severe by default.
 * @param write writes one entry, given the sink's current settings. It runs on the sink's own worker for each entry
 *   the sink's level takes, one at a time and in the order they were logged, so it may block. It is also handed
 *   the logger's warnings about entries this sink dropped, whatever its level and tags. Return an error, or throw,
 *   and [onFailure] decides what happens next. A throw from this block is caught and logged with its stack trace; the
 *   logger never throws.
 */
public fun LogSink(
    name: String,
    onFailure: SinkFailure = SinkFailure.Drop(),
    capacity: Int = 10_000,
    drop: DropPolicy = DropPolicy.LeastSevere,
    write: (entry: LogEntry, config: SinkConfig) -> EmptyResult<SinkError>,
): LogSink = LambdaSink(name, onFailure, capacity, drop, write)

private class LambdaSink(
    override val name: String,
    override val onFailure: SinkFailure,
    override val capacity: Int,
    override val drop: DropPolicy,
    private val writer: (LogEntry, SinkConfig) -> EmptyResult<SinkError>,
) : LogSink {
    override fun write(entry: LogEntry, config: SinkConfig): EmptyResult<SinkError> = writer(entry, config)
}

/**
 * A sink's settings, given with it in a [ConfiguredSink].
 *
 * ```kotlin
 * SinkConfig(level = LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG, "net.http" to LogLevel.WARN))
 * ```
 *
 * @param level the least severe entry the sink takes. An entry no configured sink takes never builds its message.
 * @param timestamp whether a [LogFormat.TEXT] line starts with its time.
 * @param tags the least severe entry the sink takes under a tag, in place of [level], whether less severe or more. A
 *   tag covers itself and the names below it, split at dots: `net` covers `net.http`, but not `network`. Of several
 *   that cover a name the longest counts. Tags are compared as written, case included. A tag that is empty or
 *   has an empty part, such as `net.`, is refused with [ConfigError.Invalid]. [Logger.configure] copies the map.
 */
public data class SinkConfig(
    val level: LogLevel = LogLevel.INFO,
    val timestamp: Timestamp = Timestamp.On,
    val tags: Map<String, LogLevel> = emptyMap(),
)

/** Whether a [LogFormat.TEXT] line carries its time. A [LogFormat.JSON] line always does. */
public enum class Timestamp {
    /** Each line starts with its local time, to the millisecond, with the offset from UTC. */
    On,

    /** The line starts at the level, for a collector such as journald that stamps each line itself. */
    Off,
}

/**
 * What a sink's worker does with an entry the sink failed to write. One made without a backoff before the first logger
 * loads what a logger needs, as a [PlatformSink] does.
 */
public sealed interface SinkFailure {
    /**
     * The entry is lost to this sink and counted in [SinkHealth.dropped], and so is every entry that reaches the
     * worker during the next [backoff], one second by default, without calling the sink. The next entry written is
     * preceded by a warning saying how many were dropped, at most one such warning a second; a close writes one still
     * pending. [SinkError.Rejected] starts no backoff, as the sink still takes other entries.
     */
    public data class Drop(val backoff: Duration = defaultBackoff()) : SinkFailure

    /**
     * The entry stays first in line and the worker tries it again after [backoff], one second by default, by itself,
     * until it is written; later entries wait behind it, and past [LogSink.capacity] give way by [LogSink.drop]. A
     * flush or close cuts the backoff short. For a destination where every entry matters, such as a log file.
     *
     * An entry the sink fails on with [SinkError.Rejected] is not tried again: it is lost and counted in
     * [SinkHealth.dropped], and the next one goes out at once. Without that, one entry a server never accepts would
     * hold up every entry behind it for good.
     *
     * ```kotlin
     * SinkFailure.Retry(1.seconds, atMost = 60.seconds)   // for a server: about 1, 2, 4, 8, 16, 32, 60, 60 s
     * ```
     *
     * @param atMost lets the pause grow, for a server that many clients would otherwise ask at the same pace while it
     *   is down: it doubles after each failure in a row, up to [atMost], and each is shortened by up to a quarter at
     *   random, so clients that failed together do not come back together. A call the sink answered, with [Ok] or
     *   [SinkError.Rejected], starts over at [backoff], and so does a flush or close, while which waits the pause does
     *   not grow. Null for the same [backoff] each time, as for a log file. Not negative, or [Logger.configure]
     *   refuses the sink.
     */
    public data class Retry(
        val backoff: Duration = defaultBackoff(),
        val atMost: Duration? = null,
    ) : SinkFailure
}

/**
 * Which entry gives way when a sink's queue is full. The entries that stay keep their order.
 *
 * ```kotlin
 * val audit = LogSink("audit", capacity = 1_000, drop = DropPolicy.Wait(max = 200.milliseconds)) { entry, _ ->
 *     store.append(entry.message)
 *     Ok(Unit)
 * }
 * ```
 */
public sealed interface DropPolicy {
    /**
     * The oldest of the least severe entries waiting, so an `ERROR` outlives a flood of `DEBUG`. An arriving entry
     * less severe than every waiting one is itself dropped.
     */
    public data object LeastSevere : DropPolicy

    /** The oldest waiting entry whatever its level, which keeps the most recent context. */
    public data object Oldest : DropPolicy

    /** The entry arriving, which keeps the lead-up to the failure. */
    public data object Newest : DropPolicy

    /**
     * The log call waits for room, blocking its thread for at most [max], then drops as [LeastSevere] does. For a
     * destination where a slower app is better than a missing line.
     *
     * A call that could wait for itself drops at once instead: one from inside a sink's write or close, the replay that
     * ends a hold, and any call on JS and Wasm, where a thread cannot wait. On an interrupted JVM thread a call waits
     * as usual, and the thread keeps its interrupt.
     *
     * Once a call has waited [max] in which the sink took nothing, no further call starts to wait for that sink until it
     * takes an entry again. A sink that hangs so costs one wait for each thread already waiting, and not one per line. A
     * call waits for all its full sinks at once, at most the longest [max] among them, and every other sink has the
     * entry before.
     *
     * @param max finite and not negative, or [Logger.configure] refuses the sink.
     */
    public data class Wait(val max: Duration) : DropPolicy
}

/** One second. As the default of every sink, it is what a sink made on a full stack loads first. */
private fun defaultBackoff(): Duration {
    if (!hasMadeLogger) makeRoomForLogger()
    return 1.seconds
}
