@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmField
import kotlin.random.Random
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The most entries a [BatchSink] gets in one call: enough that a backlog costs a file one append per few hundred
 * lines, few enough that a failed append retries or drops a bounded amount.
 */
internal const val MAX_BATCH = 256

/**
 * How many different throws one sink reports from each [ThrowSource], and one [FieldsBlock] from its runs; past that
 * they only flood the others.
 */
internal const val MAX_THROW_REPORTS = 64

/** What of a sink threw, each with reports of its own, so that no other's many throws keep one unsaid. */
internal enum class ThrowSource { RENDERING, TRANSFORM, TRANSFORMED_FIELDS, GIVEN_UP }

/** The entry written to stand for [gap]. */
internal class GapEntry(val gap: Gap, val entry: LogEntry)

/** How often a warning about dropped entries goes into a sink at most, but for the one before a close. */
private val WARNING_INTERVAL = 1.seconds

/**
 * Makes the calls of one sink's worker into the sink and its transform, one at a time, and catches all they throw. Each
 * begins with the warning about lost entries where one is due.
 *
 * @param batch the most entries of one write.
 */
internal class SinkCalls(
    configured: ConfiguredSink,
    private val name: String,
    private val batch: Int,
    private val books: SinkBooks,
    private val host: SinkHost,
) {
    private val sink: LogSink = configured.sink
    private val batches = sink as? BatchSink
    private val suspending = sink as? SuspendingSink

    /** The settings and the transform in force, which a call looks up as it begins and configure may replace then. */
    val configured = AtomicReference(configured)

    // The warning in the write of a BatchSink that failed last, to go with the same batch again: a sink that wrote a
    // part of them knows them by identity. Of the worker alone.
    private var carried: Carried? = null

    // When a warning last went in or was rejected. Of the worker alone.
    private var warnedAt: ComparableTimeMark? = null

    /** Whether the sink can only be called where a coroutine may suspend. */
    val isSuspending: Boolean
        get() = suspending != null

    /** Makes [call]. Not for a sink that [isSuspending]. */
    fun write(call: Call.Write): Action = writing(call) { entries -> hand(call, entries) }

    /** [write] for any sink. [isLost] is as in [send]. */
    suspend fun writeOrSend(call: Call.Write, isLost: BooleanArray): Action =
        if (suspending == null) write(call) else writing(call) { entries -> send(suspending, call, entries, isLost) }

    /** Makes [call]. Not for a sink that [isSuspending]. */
    fun close(call: Call.Close): Action.Returned = closing(call) { entry -> hand(call, listOf(entry)) }

    /** [close] for any sink. [isLost] is as in [send]. */
    suspend fun closeOrSend(call: Call.Close, isLost: BooleanArray): Action.Returned =
        if (suspending == null) {
            close(call)
        } else {
            closing(call) { entry -> send(suspending, call, listOf(entry), isLost) }
        }

    /** Closes a sink that was let go of in a write that is over. It was reported then, so its result is of no use. */
    fun closeLetGo() {
        try {
            val _ = host.inside { sink.close() }
        } catch (_: Throwable) {
            // As above.
        }
    }

    /** Tells a [BatchSink] what it is not handed again. Not to be called during another call into it. */
    fun tellGivenUp() {
        if (batches == null) return
        val entries = books.takeGivenUp()
        val warning = carried?.takeUnless { books.isInHand(it.batch) } ?: return tellGivenUp(entries)
        carried = null
        tellGivenUp(entries)
        tellGivenUp(listOf(warning.warning.entry))
    }

    private class Carried(val batch: Batch, val warning: GapEntry)

    /** Reports what [source] threw, unless it threw one of that class before, for the same [key]. */
    fun threw(source: ThrowSource, message: String, thrown: Throwable, key: String = "") {
        if (books.isFirstThrow(source, key, thrown)) host.threw(message, thrown)
    }

    private inline fun writing(call: Call.Write, hand: (List<LogEntry>) -> SinkError?): Action {
        if (!call.batch.isTransformed && !transform(call) || call.batch.size == 0) return Action.Skipped(call)
        return attempt(call, hand)
    }

    private fun returned(call: Call.Write, error: SinkError?) =
        Action.Returned(call, resultOf(error), spread = Random.nextDouble())

    /** Has [hand] write the batch of [call], and before it the warning if one is due, in the same call if it can. */
    private inline fun attempt(call: Call.Write, hand: (List<LogEntry>) -> SinkError?): Action {
        call.batch.answer[0] = null
        val entries = call.batch.entries
        val isDue = warnedAt?.let { it.elapsedNow() >= WARNING_INTERVAL } != false
        val again = carried?.takeIf { it.batch === call.batch }?.warning
        val warning = again ?: (if (isDue) warning(call) else null) ?: return returned(call, hand(entries))
        val isAlone = goesAlone(entries.size)
        val error = hand(if (isAlone) listOf(warning.entry) else listOf(warning.entry) + entries)
        carried = if (isFailed(error) && batches != null) Carried(call.batch, warning) else null
        warned(warning, error)
        val goesOn = when (error) {
            null -> isAlone
            // A sink that named what it refused of both together has taken the rest, which must not go out twice.
            is SinkError.Rejected -> isAlone || error.entries == null
            else -> false
        }
        if (goesOn && books.isOutOfTime) return Action.Skipped(call)
        return returned(call, if (goesOn) hand(entries) else error)
    }

    /** Whether a warning before [count] entries takes a call of its own. */
    private fun goesAlone(count: Int): Boolean = when {
        suspending != null -> books.hasRejected || count >= batch
        batches != null -> books.hasRejected
        else -> true
    }

    private inline fun closing(call: Call.Close, hand: (LogEntry) -> SinkError?): Action.Returned {
        // One that is sent could keep a program on Node running for longer than the close has.
        val unwarned = if (suspending != null && books.isOutOfTime) null else warnAtClose(call, hand)
        val lostBefore = books.lostInside
        val failures = mutableListOf(closeSink(call), unwarned)
        // What the close itself lost, such as lines a file sink could not put back.
        if (suspending == null && unwarned == null && books.lostInside > lostBefore && books.isCurrent(call)) {
            val late = warnAtClose(call, hand)
            // After any write, a failed one included, which may have opened something.
            failures += listOf(closeSink(call), late)
        }
        return Action.Returned(call, resultOf(failures.firstNotNullOfOrNull { it }), spread = 0.0)
    }

    private inline fun warnAtClose(call: Call.Close, hand: (LogEntry) -> SinkError?): SinkError? {
        val warning = warning(call) ?: return null
        val error = hand(warning.entry)
        warned(warning, error)
        if (isFailed(error)) tellGivenUp(listOf(warning.entry))
        // A sink that takes no warnings closes well without one.
        return error.takeIf { it !is SinkError.Rejected }
    }

    private fun warning(call: Call): GapEntry? = books.toTell(call)?.let { GapEntry(it, gapEntry(it)) }

    /** Notes how a call with [warning] in it ended. One that did not go in is made anew for a later call. */
    private fun warned(warning: GapEntry, error: SinkError?) {
        val isRejected = error is SinkError.Rejected && error.entries?.let(warning.entry::isIn) != false
        if (error == null || error is SinkError.Rejected) warnedAt = TimeSource.Monotonic.markNow()
        if (error == null || error is SinkError.Rejected && !isRejected) {
            books.told(warning.gap)
        } else if (isRejected) {
            tellGivenUp(listOf(warning.entry))
        }
    }

    private fun isFailed(error: SinkError?): Boolean = error != null && error !is SinkError.Rejected

    private fun tellGivenUp(entries: List<LogEntry>) {
        if (batches == null || entries.isEmpty()) return
        host.inside {
            try {
                batches.givenUp(entries)
            } catch (e: Throwable) {
                threw(ThrowSource.GIVEN_UP, "sink \"$name\" threw from givenUp", e)
            }
        }
    }

    private fun hand(call: Call, entries: List<LogEntry>): SinkError? {
        if (!books.isCurrent(call)) return SinkError.ClosedAlready
        val config = configured.load().config
        val answer = answerOf(call, entries)
        val isMade = isMadeOf(call, entries)
        return answered(call, entries, answer, isMade) {
            host.inside {
                isMade[0] = true
                val result = if (batches == null) {
                    sink.write(entries.single(), config)
                } else {
                    batches.writeBatch(entries, config)
                }
                answer[0] = result
                result.errorOrNull().answerTo(entries)
            }
        }
    }

    /** Where to note what the sink returns: with the batch of [call], unless [entries] are only a warning. */
    private fun answerOf(call: Call, entries: List<LogEntry>): Array<EmptyResult<SinkError>?> {
        val batch = (call as? Call.Write)?.batch
        return if (batch != null && entries.last() === batch.entries.last()) batch.answer else arrayOfNulls(1)
    }

    /** Where to note that the sink is handed [entries]: with [call], unless they are only a warning. */
    private fun isMadeOf(call: Call, entries: List<LogEntry>): BooleanArray =
        if (call is Call.Write && entries.last() === call.batch.entries.last()) {
            call.isMade
        } else {
            booleanArrayOf(call.isMade[0])
        }

    /**
     * Has [sink] send [entries], a part of [call].
     *
     * @param isLost one element, set while the library has failed to begin the send, which never reached the sink. If
     *   this suspends with it set, the scope around the send waits for it for ever, and this never returns.
     */
    private suspend fun send(
        sink: SuspendingSink,
        call: Call,
        entries: List<LogEntry>,
        isLost: BooleanArray,
    ): SinkError? {
        if (!books.isCurrent(call)) return SinkError.ClosedAlready
        val config = configured.load().config
        val worker = currentCoroutineContext()[ContinuationInterceptor] as CoroutineDispatcher
        val answer = answerOf(call, entries)
        val noted = call.thrown
        return answered(call, entries, answer) {
            // Not what withTimeoutOrNull returns, which is null too for a call that ends by itself after the time.
            var error: SinkError? = SinkError.Dropped(SendTimedOut(sink.timeout))
            val inside = InsideSink(worker) { block -> host.inside(block) }
            try {
                // Around the rest: where its timer cannot be had, a scope around it would wait for it for ever.
                withTimeoutOrNull(sink.timeout) {
                    orWithoutRoom(
                        call = {
                            withContext(inside) {
                                inside.around = coroutineContext[Job]
                                inside.refusal?.let { throw it }
                                val result = sink.send(entries, config)
                                answer[0] = result
                                error = result.errorOrNull().answerTo(entries)
                            }
                        },
                        failed = { thrown ->
                            if (inside.around == null) {
                                isLost[0] = true
                                noted[0] = thrown
                            }
                            throw thrown
                        },
                    )
                }
            } finally {
                isLost[0] = false
            }
            error
        }
    }

    /**
     * Notes the answer of [ask], a part of [call] that hands the sink [entries] and puts what it returns in [answer],
     * and returns it. Throws where there was no room to get as far as the sink, if [isMade] tells of that.
     */
    private inline fun answered(
        call: Call,
        entries: List<LogEntry>,
        answer: Array<EmptyResult<SinkError>?>,
        isMade: BooleanArray? = null,
        ask: () -> SinkError?,
    ): SinkError? {
        var thrown: Throwable? = null
        val noted = call.thrown
        noted[0] = null
        val error = try {
            noting(noted, ask)
        } catch (e: Throwable) {
            if (isMade != null && !isMade[0] && e.isNoRoom) throw e
            val returned = answer[0]
            if (returned != null) {
                // It broke off after the sink returned, for want of stack or memory.
                returned.errorOrNull().answerTo(entries)
            } else {
                // A CancellationException included, as nothing cancels the worker: it is the sink's own.
                thrown = e
                SinkError.Dropped(Thrown(e))
            }
        }
        val count = entries.size
        val refused = if (error is SinkError.Rejected) error.entries?.size ?: count else count
        val hasTaken = error == null || refused < count
        if (!books.answered(call, error, hasTaken)) return error
        when (error) {
            null -> Unit
            // Inside, as a report prints the error, which is code of the app's.
            is SinkError.Rejected -> host.inside { host.rejected(error) }
            else -> host.inside { host.failed(error, thrown) }
        }
        if (hasTaken) host.wrote()
        return error
    }

    /** Runs [ask] and has [noted] keep what it throws, in one step, as there may be no room for another. */
    private inline fun <T> noting(noted: Array<Any?>, ask: () -> T): T = orWithoutRoom(
        call = ask,
        failed = { thrown ->
            noted[0] = thrown
            throw thrown
        },
    )

    private fun closeSink(call: Call.Close): SinkError? {
        var thrown: Throwable? = null
        val isMade = call.isMade
        val noted = call.thrown
        noted[0] = null
        val error = try {
            noting(noted) {
                host.inside {
                    isMade[0] = true
                    sink.close().errorOrNull()
                }
            }
        } catch (e: Throwable) {
            if (!isMade[0] && e.isNoRoom) throw e
            thrown = e
            SinkError.Dropped(Thrown(e))
        }
        if (error != null && books.answered(call, error, hasTaken = false)) host.inside { host.failed(error, thrown) }
        return error
    }

    /** Has [call] write what the transform makes of its batch. False once the sink was let go of. */
    private fun transform(call: Call.Write): Boolean {
        val entries = call.batch.entries
        val change = configured.load().transform ?: return books.transformed(call, entries, lost = emptyList())
        val lost = mutableListOf<LogEntry>()
        val kept = host.inside {
            entries.mapNotNull { entry ->
                try {
                    change(entry)?.takeIf { it.level != LogLevel.OFF }?.let(::withTextKeys)
                } catch (e: Throwable) {
                    // Not written unchanged, which could give away what the transform was to remove.
                    lost += entry
                    threw(ThrowSource.TRANSFORM, "sink \"$name\" drops entries its transform throws on", e)
                    null
                }
            }
        }
        return books.transformed(call, kept, lost)
    }

    private fun withTextKeys(entry: LogEntry): LogEntry {
        val fields = try {
            entry.fields.withTextKeys()
        } catch (e: Throwable) {
            threw(ThrowSource.TRANSFORMED_FIELDS, "sink \"$name\" cannot read its transform's fields", e)
            fieldsThrew(e)
        }
        return if (fields === entry.fields) entry else entry.copy(fields = fields)
    }
}

/**
 * [worker] with this thread inside the sink, by [inside], for each piece it runs of a call that suspends. In between,
 * other code runs on the thread, whose log calls this sink must still get.
 */
internal class InsideSink(
    private val worker: CoroutineDispatcher,
    private val inside: (() -> Unit) -> Unit,
) : CoroutineDispatcher() {
    /** The job of the worker's own scope around the sink's code; null until that runs. */
    @Volatile
    @JvmField
    var around: Job? = null

    /**
     * What the dispatcher threw as it was given the send, which then fails with that and never reaches the sink, though
     * the dispatcher may run it all the same; null for nothing, or where the send had begun by then.
     */
    @Volatile
    @JvmField
    var refusal: Throwable? = null

    /**
     * Whether [job] is the worker's own, and not of a coroutine the sink started, which it may go on without, as it
     * does without a send that was refused.
     */
    fun isAround(job: Job?): Boolean = refusal == null && around.let { it == null || it === job }

    override fun dispatch(context: CoroutineContext, block: Runnable) =
        worker.dispatch(context, Runnable { inside { block.run() } })
}

internal fun resultOf(error: SinkError?): EmptyResult<SinkError> = if (error == null) Ok(Unit) else Err(error)
