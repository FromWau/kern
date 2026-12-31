@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.errorOrNull
import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.jvm.JvmField
import kotlin.random.Random
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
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

    /** Begins [call], with whatever comes before its first [Step.Hand]. */
    fun begin(call: Call): Step = when (call) {
        is Call.Write -> beginWrite(call)
        is Call.Close -> beginClose(call)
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

    private fun beginWrite(call: Call.Write): Step {
        val isKept = call.batch.isTransformed || transform(call)
        if (!isKept || call.batch.size == 0) return Step.Report(Action.Skipped(call))
        call.batch.answer[0] = null
        val entries = call.batch.entries
        val isDue = warnedAt?.let { it.elapsedNow() >= WARNING_INTERVAL } != false
        val again = carried?.takeIf { it.batch === call.batch }?.warning
        val warning = again ?: (if (isDue) warning(call) else null) ?: return handBatch(call)
        // Before the batch, in the same call into the sink if it can.
        val isAlone = goesAlone(entries.size)
        return Step.Hand(call, if (isAlone) listOf(warning.entry) else listOf(warning.entry) + entries) { error ->
            carried = if (isFailed(error) && batches != null) Carried(call.batch, warning) else null
            warned(warning, error)
            val goesOn = when (error) {
                null -> isAlone
                // A sink that named what it refused of both together has taken the rest, which must not go out twice.
                is SinkError.Rejected -> isAlone || error.entries == null
                else -> false
            }
            when {
                !goesOn -> returned(call, error)
                books.isOutOfTime -> Step.Report(Action.Skipped(call))
                else -> handBatch(call)
            }
        }
    }

    private fun handBatch(call: Call.Write): Step =
        Step.Hand(call, call.batch.entries) { error -> returned(call, error) }

    private fun returned(call: Call.Write, error: SinkError?): Step =
        Step.Report(Action.Returned(call, resultOf(error), spread = Random.nextDouble()))

    /** Whether a warning before [count] entries takes a call of its own. */
    private fun goesAlone(count: Int): Boolean = when {
        suspending != null -> books.hasRejected || count >= batch
        batches != null -> books.hasRejected
        else -> true
    }

    private fun beginClose(call: Call.Close): Step {
        // One that is sent could keep a program on Node running for longer than the close has.
        if (suspending != null && books.isOutOfTime) return closeAfter(call, unwarned = null)
        return warningAtClose(call) { unwarned -> closeAfter(call, unwarned) }
    }

    /** Closes the sink, after a warning that failed with [unwarned]; null for none or one that went in. */
    private fun closeAfter(call: Call.Close, unwarned: SinkError?): Step {
        val lostBefore = books.lostInside
        val error = closeSink(call) ?: unwarned
        // What the close itself lost, such as lines a file sink could not put back.
        val hasLost = suspending == null && unwarned == null && books.lostInside > lostBefore && books.isCurrent(call)
        if (!hasLost) return closed(call, error)
        // Closed again after any write, a failed one included, which may have opened something.
        return warningAtClose(call) { late ->
            val again = closeSink(call)
            closed(call, error ?: again ?: late)
        }
    }

    private fun closed(call: Call.Close, error: SinkError?): Step =
        Step.Report(Action.Returned(call, resultOf(error), spread = 0.0))

    /** Hands the sink a warning if there is one to give, and goes on with [then], given why it did not go in. */
    private fun warningAtClose(call: Call.Close, then: (SinkError?) -> Step): Step {
        val warning = warning(call) ?: return then(null)
        return Step.Hand(call, listOf(warning.entry)) { error ->
            warned(warning, error)
            if (isFailed(error)) tellGivenUp(listOf(warning.entry))
            // A sink that takes no warnings closes well without one.
            then(error.takeIf { it !is SinkError.Rejected })
        }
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

    /** Has the sink take what [step] hands it, and returns with what error. Not for a sink that [isSuspending]. */
    fun hand(step: Step.Hand): SinkError? {
        val call = step.call
        val entries = step.entries
        if (!books.isCurrent(call)) return SinkError.ClosedAlready
        val config = configured.load().config
        val answer = answerOf(call, entries)
        val isMade = isMadeOf(call, entries)
        val noted = call.thrown
        noted[0] = null
        var thrown: Throwable? = null
        val error = try {
            noting(noted) {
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
        } catch (e: Throwable) {
            if (!isMade[0] && e.isNoRoom) throw e
            val returned = answer[0]
            if (returned != null) {
                // It broke off after the sink returned, for want of stack or memory.
                returned.errorOrNull().answerTo(entries)
            } else {
                thrown = e
                SinkError.Dropped(Thrown(e))
            }
        }
        return answered(call, entries, error, thrown)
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
     * Has the [SuspendingSink] send what [step] hands it: up to where that first suspends on this thread, and the rest
     * in a coroutine that nobody waits for. Where [Step.Hand.isOut] after this, [wake] is called once
     * [Step.Hand.hasEnded], and then [sent] gives what came of it.
     */
    fun send(
        step: Step.Hand,
        scope: CoroutineScope,
        worker: CoroutineDispatcher,
        wake: () -> Unit,
    ) {
        val sink = suspending!!
        if (!books.isCurrent(step.call)) return step.end(SinkError.ClosedAlready)
        val config = configured.load().config
        val answer = answerOf(step.call, step.entries)
        host.inside {
            // With a job of its own, as that of all the logger's tasks would keep one that never ends in memory. On
            // this thread up to its first wait, so that no send is on its way to begin, which could get lost.
            var around: Job? = null
            val inside = InsideSink(worker, inside = { block -> host.inside(block) }) { job, thrown ->
                // The rest of the send, which the library then forgets, though the dispatcher may run it all the same.
                if (job === around && !step.hasEnded) {
                    step.end(thrown)
                    wake()
                }
            }
            val sending = scope.launch(
                Job() + inside,
                CoroutineStart.UNDISPATCHED,
            ) {
                // Not what withTimeoutOrNull returns, which is null too for a call that ends by itself after that.
                var error: SinkError? = SinkError.Dropped(SendTimedOut(sink.timeout))
                try {
                    withTimeoutOrNull(sink.timeout) {
                        around = coroutineContext[Job]
                        val result = sink.send(step.entries, config)
                        error = result.errorOrNull().answerTo(step.entries)
                        answer[0] = result
                    }
                    step.end(error)
                } catch (e: Throwable) {
                    // A CancellationException included, as only the logger cancels this and then has no use for it. One
                    // that comes after the sink's answer is of the library.
                    if (answer[0] == null) step.end(e) else step.end(error)
                }
                if (step.isOut) wake()
            }
            step.sending = sending
            if (!step.hasEnded) {
                step.isOut = true
                // For a wait that the library could not end, as where no thread can be had for the rest.
                val _ = sending.invokeOnCompletion { cause ->
                    if (!step.hasEnded) {
                        step.end(cause ?: IllegalStateException("the send stopped"))
                        wake()
                    }
                }
            }
        }
    }

    /** What came of the [send] of [step], which has ended. */
    fun sent(step: Step.Hand): SinkError? {
        val thrown = step.thrown
        // What is left of it where it broke off.
        if (thrown != null) orWithoutRoom(call = { step.sending?.cancel() }, failed = {})
        val error = if (thrown == null) step.error else SinkError.Dropped(Thrown(thrown))
        return answered(step.call, step.entries, error, thrown)
    }

    /** Has the books and the host know that [call] ended with [error] for [entries], and returns that. */
    private fun answered(
        call: Call,
        entries: List<LogEntry>,
        error: SinkError?,
        thrown: Throwable?,
    ): SinkError? {
        val count = entries.size
        val refused = if (error is SinkError.Rejected) error.entries?.size ?: count else count
        val hasTaken = error == null || refused < count
        if (!books.answered(call, error, hasTaken)) return error
        // Inside, as a report prints the error, which is code of the app's. One there is no room for is in the health.
        orWithoutRoom(
            call = {
                when (error) {
                    null -> Unit
                    is SinkError.Rejected -> host.inside { host.rejected(error) }
                    else -> host.inside { host.failed(error, thrown) }
                }
            },
            failed = {},
        )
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

/** What a call into a sink does next. */
internal sealed interface Step {
    /**
     * Have the sink take [entries], a part of [call], and go on with [then], given the error of that. The rest is for
     * a send, which may end on another thread.
     */
    class Hand(
        val call: Call,
        val entries: List<LogEntry>,
        val then: (SinkError?) -> Step,
    ) : Step {
        /** Whether the send was still under way as whoever began it went on. */
        // Whoever ends the send reads this after it has ended, and the other sets it before a look at that: one of them
        // sees the other.
        @Volatile
        @JvmField
        var isOut: Boolean = false

        @Volatile
        @JvmField
        var hasEnded: Boolean = false

        /** The coroutine of the send; null for none. */
        var sending: Job? = null

        /** Whether the library gave up on the rest of the send, as on a full heap. Nothing else cancels it. */
        val isBroken: Boolean
            get() = isOut && !hasEnded && sending?.isCancelled == true

        var error: SinkError? = null
            private set

        var thrown: Throwable? = null
            private set

        fun end(error: SinkError?) {
            this.error = error
            hasEnded = true
        }

        fun end(thrown: Throwable) {
            this.thrown = thrown
            hasEnded = true
        }
    }

    /** The call is over. */
    class Report(val action: Action) : Step
}

/**
 * [worker] with this thread inside the sink, by [inside], for each piece it runs of a call that suspends. In between,
 * other code runs on the thread, whose log calls this sink must still get. [refused] is told the job of a piece that
 * [worker] threw at.
 */
private class InsideSink(
    private val worker: CoroutineDispatcher,
    private val inside: (() -> Unit) -> Unit,
    private val refused: (job: Job?, thrown: Throwable) -> Unit,
) : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) {
        try {
            worker.dispatch(context, Runnable { inside { block.run() } })
        } catch (e: Throwable) {
            refused(context[Job], e)
            throw e
        }
    }
}

internal fun resultOf(error: SinkError?): EmptyResult<SinkError> = if (error == null) Ok(Unit) else Err(error)
