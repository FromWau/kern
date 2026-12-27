@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.update
import kotlin.concurrent.atomics.updateAndFetch
import kotlin.jvm.JvmField
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What an entry has under `fields` in place of those of a block that was running already. */
internal const val FIELDS_SKIPPED = "<fields skipped, their block was running already>"

/** How many blocks may run inside each other on one thread, for blocks that make new loggers without end. */
internal const val MAX_NESTED_RUNS = 4

/**
 * How long after a call first gave up on a run others stop waiting for it. Not at once: a run that waits for a lock
 * which a logging thread holds goes on when that thread gives up.
 */
private inline val HANGS_AFTER: Duration get() = 1.seconds

/** How many threads may wait for one run. Each adds itself to a list it copies, so many more cost seconds. */
private const val MAX_WAITING = 1_000

/** What one or more calls of [TaggedLogger.fields] add. */
internal sealed interface FieldsPart

/** Fields that are the same for every entry. Entries share [values], so it must be a map nobody can write to. */
internal class FixedFields(val values: Map<String, Any?>) : FieldsPart

/** What the calls of [TaggedLogger.fields] add, the first call's first. */
internal class BoundFields(private val parts: List<FieldsPart>) {
    operator fun plus(block: FieldsBlock): BoundFields = BoundFields(parts + block)

    operator fun plus(fields: Map<String, Any?>): BoundFields {
        val last = parts.lastOrNull() as? FixedFields
        val fixed = FixedFields(
            buildMap {
                if (last != null) putAll(last.values)
                putAll(fields)
            },
        )
        return BoundFields((if (last == null) parts else parts.dropLast(1)) + fixed)
    }

    /**
     * What each part adds to one entry, and then [own], a later value of a key replacing an earlier one. A block that
     * throws or is skipped leaves a placeholder. [onThrow] is told the first throw of each class from a block, and
     * [onSkip] the first time a block is skipped because [wait] was over before its runs on other threads were.
     */
    inline fun with(
        own: Map<String, Any?>,
        wait: FieldsWait,
        onThrow: (Throwable) -> Unit,
        onSkip: () -> Unit,
    ): Map<String, Any?> {
        val onlyPart = parts.singleOrNull()
        if (onlyPart is FixedFields && own.isEmpty()) return onlyPart.values
        val all = mutableMapOf<String, Any?>()
        for (part in parts) {
            val block = when (part) {
                is FixedFields -> {
                    all.putAll(part.values)
                    continue
                }
                is FieldsBlock -> part
            }
            try {
                if (!block.addTo(all, wait, onSkip)) all += skippedFields()
            } catch (e: Throwable) {
                keepInterrupt(e)
                val report = block.reportDue(e)
                if (report != null) {
                    try {
                        onThrow(e)
                    } catch (failed: Throwable) {
                        report.hasFailed.store(true)
                        throw failed
                    }
                }
                all += fieldsThrew(e)
            }
        }
        all.putAll(own)
        return all
    }
}

/**
 * One block of [TaggedLogger.fields], run by one thread at a time. A block may wait for work on a pool whose threads
 * log through the same logger. Were they to run it too, each would wait for a thread of that pool to be free, and none
 * would go on. So a call waits for the run under way, which a block that only reads ends at once, and skips the block
 * when it does not get its turn in time.
 */
internal class FieldsBlock(private val read: FieldsScope.() -> Unit) : FieldsPart {
    private val lastRun = AtomicReference<FieldsRun?>(null)
    private val wasSkipped = AtomicBoolean(false)
    private val reports = AtomicReference<Map<KClass<*>, ThrowReport>>(emptyMap())

    /** Adds the fields of the block to [all], none when it throws; false when it is skipped. */
    inline fun addTo(
        all: MutableMap<String, Any?>,
        wait: FieldsWait,
        onSkip: () -> Unit,
    ): Boolean {
        val outer = fieldsRun?.orOuterUnderWay()
        if (outer != null && (outer.depth == MAX_NESTED_RUNS || outer.includes(this))) return false
        val run = FieldsRun(this, outer)
        try {
            do {
                val last = lastRun.load()
                val isFree = last == null || wait.untilOver(last) {
                    if (wasSkipped.compareAndSet(expectedValue = false, newValue = true)) onSkip()
                }
                if (!isFree) return false
            } while (!lastRun.compareAndSet(last, run))
            fieldsRun = run
            val scope = FieldsScope()
            scope.read()
            all.putAll(scope.added)
        } finally {
            run.isOver = true
            fieldsRun = outer
            run.wakeWaiting()
        }
        return true
    }

    /**
     * The report to make of [e]; null when one of its class was made or is being made, or once [MAX_THROW_REPORTS]
     * classes have one.
     */
    fun reportDue(e: Throwable): ThrowReport? {
        val due = ThrowReport()
        val after = reports.updateAndFetch { before ->
            val earlier = before[e::class]
            val isDue = if (earlier == null) before.size < MAX_THROW_REPORTS else earlier.hasFailed.load()
            if (isDue) before + (e::class to due) else before
        }
        return due.takeIf { after[e::class] === it }
    }
}

/** The report of one class of throw from a [FieldsBlock]. */
internal class ThrowReport {
    /** Whether the next throw of the class has to be reported instead. No getter, a call more on a full stack. */
    @JvmField
    val hasFailed = AtomicBoolean(false)
}

/** A run of [block] on one thread, inside that of [outer]. */
internal class FieldsRun(
    private val block: FieldsBlock,
    private val outer: FieldsRun?,
) {
    val depth: Int = (outer?.depth ?: 0) + 1

    /**
     * All that tells whether this run is under way. A field rather than an atomic, as setting it takes no call, for
     * which a full stack may have no room: the run would count as under way for good.
     */
    @JvmField
    @Volatile
    var isOver: Boolean = false

    /** When a call first waited for this run in vain. */
    val givenUpAt = AtomicReference<TimeMark?>(null)

    val waiting = AtomicReference<List<ParkableThread>>(emptyList())

    fun includes(block: FieldsBlock): Boolean = this.block === block || outer?.includes(block) == true

    /** This run, or the innermost around it that is not over: a full stack can leave one that is on its thread. */
    fun orOuterUnderWay(): FieldsRun? = if (isOver) outer?.orOuterUnderWay() else this

    /** Whether this run hangs, or has so many waiting for it already that one more would only cost time. */
    fun isNoUseToAwait(): Boolean =
        givenUpAt.load()?.let { it.elapsedNow() >= HANGS_AFTER } == true || waiting.load().size >= MAX_WAITING

    fun giveUp() {
        val now: TimeMark = TimeSource.Monotonic.markNow()
        val _ = givenUpAt.compareAndSet(null, now)
    }

    /** Blocks the calling thread until this run is over, or until [limit]; returns whether it is over. */
    fun awaitOver(limit: TimeMark): Boolean {
        val thread = currentParkableThread()
        waiting.update { it + thread }
        parkUntil(thread, limit) { isOver }
        if (isOver) return true
        // A run that never ends would gather every thread that logs.
        waiting.update { it - thread }
        return false
    }

    /** To call once [isOver] is set, so a thread that begins to wait meanwhile sees that. */
    fun wakeWaiting() {
        waiting.load().forEach { it.unpark() }
    }
}

/** How long one log call may still wait, for all of its blocks together. [onWait] runs before each wait. */
internal class FieldsWait(
    private var left: Duration,
    private val onWait: (() -> Unit)?,
) {
    /**
     * Waits until [run] is over; false when it is not, which [onTimeUp] is told if this waited for it. It does not when
     * earlier blocks took all the time, or when waiting is of no use.
     */
    inline fun untilOver(run: FieldsRun, onTimeUp: () -> Unit): Boolean {
        if (run.isOver) return true
        if (!left.isPositive() || run.isNoUseToAwait()) return false
        onWait?.invoke()
        val start = TimeSource.Monotonic.markNow()
        val isOver = run.awaitOver(start + left)
        left -= start.elapsedNow()
        if (!isOver) {
            run.giveUp()
            onTimeUp()
        }
        return isOver
    }
}

// Made at each use, as this file must have no initializer: it loads when a block throws, which may be on a full heap.
private fun skippedFields(): Map<String, Any?> = mapOf("fields" to FIELDS_SKIPPED)

/** What stands in an entry for the fields that could not be read because of [thrown]. */
internal fun fieldsThrew(thrown: Throwable): Map<String, Any?> =
    mapOf("fields" to "<fields threw ${thrown.className}>")
