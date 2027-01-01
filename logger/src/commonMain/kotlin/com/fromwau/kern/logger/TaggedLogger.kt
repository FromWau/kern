package com.fromwau.kern.logger

import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlin.jvm.JvmField

/**
 * A [Logger] that already knows where its entries come from, so a call site names only the level.
 *
 * ```kotlin
 * private val log = Log.tag("Scanner")
 *
 * log.i { "scan complete" }
 * log.i("count" to files.size, "cached" to true, "user" to session?.userId) { "scan complete" }
 * log.e(cause) { "scan failed" }
 * log.w(DbError.NotFound(id)) { "no such user" }
 * ```
 *
 * Each level has three forms: fields only, a [Throwable] whose stack trace is written under the message, and a
 * [ResultError] written as `error=...`. Fields are rendered as a `fields` object under [LogFormat.JSON] and as
 * `key=value` after the message under [LogFormat.TEXT]. A number or a `Boolean` becomes that JSON literal, null
 * becomes `null`, NaN and the infinities become strings, and anything else is written as its `toString()`, taken
 * when the sink writes the entry, so pass values that will not change. A key passed twice keeps its last value.
 *
 * [fields] makes a logger that adds the same fields to every entry, such as a request id.
 *
 * Every `message` block is built only when a configured sink takes the level. A throw from it is caught and written
 * with its stack trace to standard error and to the sinks; the logger never throws. The entry is logged with
 * `<message threw ...>` in place of its message, and a [Throwable] it was given stays as it was. A field value whose
 * `toString()` throws is written as `<toString() threw ...>`, and the throw is written with its stack trace to
 * standard error and to the logger's other sinks.
 */
public class TaggedLogger internal constructor(
    private val tag: String,
    private val logger: Logger,
    private val bound: BoundFields? = null,
) {
    @JvmField
    internal val noRoom: Array<IntArray> = logger.noRoomInForce

    internal val levels: Array<LogLevel> = logger.levels

    /**
     * Logs at [LogLevel.VERBOSE].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun v(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.VERBOSE, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.VERBOSE], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun v(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.VERBOSE, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.VERBOSE], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun v(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.VERBOSE, error = error, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.DEBUG].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun d(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.DEBUG, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.DEBUG], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun d(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.DEBUG, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.DEBUG], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun d(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.DEBUG, error = error, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.INFO].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun i(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.INFO, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.INFO], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun i(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.INFO, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.INFO], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun i(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.INFO, error = error, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WARN].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun w(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WARN, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WARN], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun w(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WARN, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WARN], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun w(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WARN, error = error, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.ERROR].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun e(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.ERROR, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.ERROR], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun e(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.ERROR, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.ERROR], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun e(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.ERROR, error = error, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WTF].
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun wtf(vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WTF, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WTF], with [throwable]'s stack trace under the message.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun wtf(throwable: Throwable?, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WTF, throwable, fields = fields, message = message)
    }

    /**
     * Logs at [LogLevel.WTF], with [error] after the fields.
     *
     * @param message built only when a configured sink takes the level. A throw from this block is caught and
     *   logged with its stack trace; the logger never throws.
     */
    public fun wtf(error: ResultError, vararg fields: Pair<String, Any?>, message: () -> String) {
        log(Severity.WTF, error = error, fields = fields, message = message)
    }

    /**
     * This logger with [fields] added to each entry, such as the id of the request at hand:
     *
     * ```kotlin
     * val log = Log.tag("Checkout").fields("request" to request.id)
     * log.i("order" to 7) { "paid" }   // request=r1 order=7
     * ```
     *
     * Calls add up, those with a block included. On a key in several of them, the later call wins, and the fields
     * passed with the entry win over all. This logger itself stays as it was.
     *
     * @param fields read now, once. As with an entry's own, a value's `toString()` is taken when a sink writes an
     *   entry, so pass values that will not change. For values to read anew for each entry, pass a block.
     */
    public fun fields(vararg fields: Pair<String, Any?>): TaggedLogger =
        if (fields.isEmpty()) this else TaggedLogger(tag, logger, bound.orNone() + fields.asFields())

    /**
     * This logger with the fields that [fields] adds, read anew for each entry:
     *
     * ```kotlin
     * val log = Log.tag("Checkout").fields {
     *     "user" to session.user
     *     if (session.isTest) "test" to true
     *     putAll(session.labels)
     * }
     * ```
     *
     * Calls add up, those with fixed fields included. On a key in several of them, the later call wins, and the fields
     * passed with the entry win over all. This logger itself stays as it was.
     *
     * @param fields run once for each entry some sink takes, or that a hold keeps, on the thread that logs it. Threads
     *   that log at the same time run it at the same time, so what it reads must be safe to read from several. Only
     *   what it adds to its [FieldsScope] counts, not its last value. The log call takes as long as this block does, so
     *   read values that are at hand and do not wait for another thread: one that logs through this logger runs the
     *   block too, and may wait in turn. A throw from this block is caught and logged with its stack trace, once for
     *   each class of throw for the life of the block; the logger never throws. Each entry is still logged, with
     *   `<fields threw ...>` under the key `fields` in place of all this block added, and every other field. An entry
     *   that this block itself logs through this logger has `<fields skipped, ...>` there.
     */
    public fun fields(fields: FieldsScope.() -> Unit): TaggedLogger =
        TaggedLogger(tag, logger, bound.orNone() + FieldsBlock(fields))

    private fun BoundFields?.orNone(): BoundFields = this ?: BoundFields(emptyList())

    /**
     * Whether an entry logged at [level] right now would build its message: when some configured sink takes [level] for
     * this logger's tag, by its [SinkConfig.level] and [SinkConfig.tags]. For work that is dear to prepare and does not
     * fit in a message block:
     *
     * ```kotlin
     * if (log.takes(LogLevel.DEBUG)) {
     *     val stats = index.collectStats()
     *     log.d("terms" to stats.terms, "bytes" to stats.bytes) { "index read" }
     * }
     * ```
     *
     * During a hold it is true for every level, since [Logger.holdUntilConfigured] keeps each entry until the config
     * decides. After [Logger.close] it answers as before, since the sinks stay configured and take the next entry.
     * [LogLevel.OFF] is never taken. Another thread may change the config right after the answer.
     */
    public fun takes(level: LogLevel): Boolean = logger.takes(tag, level)

    // Inline, so that the call of the app's itself catches that there is no room to begin. Then it counts the entry
    // without a call, and so without a look at a property of another object, which is one on JS.
    @Suppress("NOTHING_TO_INLINE")
    private inline fun log(
        severity: Int,
        throwable: Throwable? = null,
        error: ResultError? = null,
        fields: Array<out Pair<String, Any?>>,
        noinline message: () -> String,
    ) {
        var owed: Owed? = null
        orWithoutRoom(
            call = {
                val level = levels[severity]
                val now = logger.owedOrNull(level)
                owed = now
                if (now != null) send(level, throwable, error, fields, message, now)
            },
            failed = { countOwed(owed, noRoom[0], noRoomCell(severity)) },
        )
    }

    /** For the functions beside this class, as [Logger.owedOrNull]. */
    @Suppress("NOTHING_TO_INLINE")
    internal inline fun owedOrNull(level: LogLevel): Owed? = logger.owedOrNull(level)

    @Suppress("NOTHING_TO_INLINE")
    internal inline fun send(
        level: LogLevel,
        throwable: Throwable?,
        error: ResultError?,
        fields: Array<out Pair<String, Any?>>,
        noinline message: () -> String,
        owed: Owed,
    ): Unit = logger.buildAndSend(
        tag,
        level,
        throwable,
        error,
        fields.asFields(),
        copyFields = false,
        bound,
        at = null,
        message,
        owed,
    )

    /** What [level] picks for [error], or [LogLevel.ERROR] with a report when it throws. */
    // Not inline, as a caller with a smaller frame finds room for it, and so to count, on a fuller stack.
    internal fun <E : ResultError> levelOrError(error: E, level: (E) -> LogLevel): LogLevel = try {
        level(error)
    } catch (e: Throwable) {
        keepInterrupt(e)
        try {
            logger.reportThrow("the level of an entry tagged \"$tag\" threw", e, from = currentWriter, sink = null)
        } catch (_: Throwable) {
            // No room on the stack or heap for the report, which must not end the app.
        }
        LogLevel.ERROR
    }
}

/**
 * Logs this result's error at [LogLevel.ERROR], when it is one, and returns this result unchanged:
 *
 * ```kotlin
 * val user = repository.find(id).logError(log, "id" to id) { "lookup failed" }
 * ```
 *
 * @param message built only for an error, and only when a configured sink takes [LogLevel.ERROR]. A throw from this
 *   block is caught and logged with its stack trace; the logger never throws.
 */
@IgnorableReturnValue
public fun <S, E : ResultError> Result<S, E>.logError(
    log: TaggedLogger,
    vararg fields: Pair<String, Any?>,
    message: () -> String,
): Result<S, E> {
    var owed: Owed? = null
    // In this file and with nothing around it, as a full stack has no room for a call to what would share it: see
    // TaggedLogger.log.
    orWithoutRoom(
        call = {
            if (this is Result.Error) {
                val now = log.owedOrNull(log.levels[Severity.ERROR])
                owed = now
                if (now != null) log.send(log.levels[Severity.ERROR], null, error, fields, message, now)
            }
        },
        failed = { if (isErrorWithoutCall) countOwed(owed, log.noRoom[0], noRoomCell(Severity.ERROR)) },
    )
    return this
}

/**
 * Logs this result's error at [level], when it is one, and returns this result unchanged:
 *
 * ```kotlin
 * val cached = cache.find(id).logError(log, level = LogLevel.DEBUG) { "not cached" }
 * ```
 *
 * @param level the level the error is logged at; [LogLevel.OFF] logs nothing.
 * @param message built only for an error, and only when a configured sink takes [level]. A throw from this block is
 *   caught and logged with its stack trace; the logger never throws.
 */
@IgnorableReturnValue
public fun <S, E : ResultError> Result<S, E>.logError(
    log: TaggedLogger,
    vararg fields: Pair<String, Any?>,
    level: LogLevel,
    message: () -> String,
): Result<S, E> {
    var owed: Owed? = null
    orWithoutRoom(
        call = {
            if (this is Result.Error) {
                val now = log.owedOrNull(level)
                owed = now
                if (now != null) log.send(level, null, error, fields, message, now)
            }
        },
        failed = { if (isErrorWithoutCall) countOwed(owed, log.noRoom[0], noRoomCell(severityIn(log.levels, level))) },
    )
    return this
}

/**
 * Logs this result's error, when it is one, at the level [level] picks for it, and returns this result unchanged:
 *
 * ```kotlin
 * val user = repository.find(id).logError(
 *     log,
 *     "id" to id,
 *     level = { error -> if (error is DbError.NotFound) LogLevel.INFO else LogLevel.ERROR },
 * ) { "lookup failed" }
 * ```
 *
 * @param level run once for an error, on the calling thread, and never for a success; [LogLevel.OFF] logs nothing. A
 *   throw from this block is caught and logged with its stack trace, and the error is logged at [LogLevel.ERROR].
 * @param message built only for an error, and only when a configured sink takes the level picked. A throw from this
 *   block is caught and logged with its stack trace; the logger never throws.
 */
@IgnorableReturnValue
public fun <S, E : ResultError> Result<S, E>.logError(
    log: TaggedLogger,
    vararg fields: Pair<String, Any?>,
    level: (E) -> LogLevel,
    message: () -> String,
): Result<S, E> {
    var owed: Owed? = null
    var picked: LogLevel? = null
    orWithoutRoom(
        call = {
            if (this is Result.Error) {
                val pickedNow = log.levelOrError(error, level)
                picked = pickedNow
                val now = log.owedOrNull(pickedNow)
                owed = now
                if (now != null) log.send(pickedNow, null, error, fields, message, now)
            }
        },
        failed = {
            // At the level of an error whose level could not be picked.
            val severity = picked?.let { severityIn(log.levels, it) } ?: Severity.ERROR
            if (isErrorWithoutCall) countOwed(owed, log.noRoom[0], noRoomCell(severity))
        },
    )
    return this
}

private fun Array<out Pair<String, Any?>>.asFields(): Map<String, Any?> = if (isEmpty()) emptyMap() else toMap()
