package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.getOrElse
import kotlin.time.Duration
import kotlinx.coroutines.CoroutineScope

/** What a config change does with one sink of the new list. */
internal sealed interface SinkPlan {
    val name: String

    /** A sink in both lists, which keeps its handle. */
    class Kept(val installed: InstalledSink) : SinkPlan {
        override val name: String
            get() = installed.name
    }

    /** A new sink's properties, read once and checked. */
    class Settings(
        val sink: LogSink,
        override val name: String,
        val onFailure: SinkFailure,
        val capacity: Int,
        val drop: DropPolicy,
        val batch: Int,
        val gather: Duration,
        val sendTimeout: Duration,
    ) : SinkPlan {
        fun install(
            configured: ConfiguredSink,
            owner: Logger,
            scope: CoroutineScope,
            terms: SinkTerms,
        ) = InstalledSink(configured, owner, name, onFailure, capacity, drop, batch, gather, sendTimeout, scope, terms)
    }
}

/** Reads what the app set in [sink], and refuses what no sink can work with. */
internal fun settingsOf(sink: LogSink): Result<SinkPlan.Settings, ConfigError> {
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
    val settings = SinkPlan.Settings(sink, name, sink.onFailure, sink.capacity, sink.drop, batch, gather, sendTimeout)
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
