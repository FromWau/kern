@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndUpdate
import kotlin.concurrent.atomics.update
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
 * How many threads may run a block at the same time. A block that waits for work on the pool it is logged from would
 * otherwise hold all threads of that pool, each waiting for a thread to be free, and none would go on.
 */
internal const val MAX_RUNS_AT_ONCE = 3

/**
 * How long after a call first gave up on a run others stop waiting for it. Not at once: a run that waits for a lock
 * which a logging thread holds goes on when that thread gives up.
 */
private val HANGS_AFTER: Duration = 1.seconds

/** How many threads may wait for one run. Each adds itself to a list it copies, so many more cost seconds. */
private const val MAX_WAITING = 1_000

/** The blocks given to [TaggedLogger.fields], the first call's first. */
internal class BoundFields(private val blocks: List<FieldsBlock>) {
    operator fun plus(block: () -> Map<String, Any?>): BoundFields = BoundFields(blocks + FieldsBlock(block))

    /**
     * What each block returns for one entry, and then [own], a later value of a key replacing an earlier one. A block
     * that throws or is skipped leaves a placeholder. [onThrow] is told the first throw of each class from a block, and
     * [onSkip] the first time a block is skipped because [wait] was over before its runs on other threads were.
     */
    inline fun with(
        own: Map<String, Any?>,
        wait: FieldsWait,
        onThrow: (Throwable) -> Unit,
        onSkip: () -> Unit,
    ): Map<String, Any?> {
        val all = mutableMapOf<String, Any?>()
        for (block in blocks) {
            try {
                if (!block.addTo(all, wait, onSkip)) all += skippedFields
            } catch (e: Throwable) {
                keepInterrupt(e)
                if (block.isNewThrow(e)) onThrow(e)
                all += fieldsThrew(e)
            }
        }
        all.putAll(own)
        return all
    }
}

/**
 * One block of [TaggedLogger.fields]. A block may wait for a thread that logs through the same logger. Were it to run
 * there too, it would wait again, and in a pool of one thread that second run would never end. Whether a run waits for
 * the calling thread cannot be seen, so a call first waits for the runs under way as it arrives, and skips the block
 * when they go on for too long. Runs that begin later count only while [MAX_RUNS_AT_ONCE] of them leave it no place.
 */
internal class FieldsBlock(private val read: () -> Map<String, Any?>) {
    val runs = AtomicReference<List<FieldsRun>>(emptyList())
    private val wasSkipped = AtomicBoolean(false)
    private val thrown = AtomicReference<Set<KClass<*>>>(emptySet())

    /** Adds what the block returns to [all]; false when it is skipped. */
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
                val isOver = wait.untilOver(runs.load()) {
                    if (wasSkipped.compareAndSet(expectedValue = false, newValue = true)) onSkip()
                }
                if (!isOver) return false
            } while (!begins(run))
            fieldsRun = run
            all.putAll(read())
        } finally {
            run.isOver = true
            fieldsRun = outer
            run.wakeWaiting()
        }
        return true
    }

    /** Counts [run] as under way, and returns true, unless [MAX_RUNS_AT_ONCE] others are. */
    private fun begins(run: FieldsRun): Boolean {
        while (true) {
            val before = runs.load()
            val underWay = before.underWay()
            if (underWay.size >= MAX_RUNS_AT_ONCE) return false
            if (runs.compareAndSet(before, underWay + run)) return true
        }
    }

    /** Whether no throw of [e]'s class came from this block before, for at most [MAX_THROW_REPORTS] classes. */
    fun isNewThrow(e: Throwable): Boolean {
        val before = thrown.fetchAndUpdate { if (it.size < MAX_THROW_REPORTS) it + e::class else it }
        return before.size < MAX_THROW_REPORTS && e::class !in before
    }
}

/** A run of [block] on one thread, inside that of [outer]. */
internal class FieldsRun(
    private val block: FieldsBlock,
    private val outer: FieldsRun?,
) {
    val depth: Int = (outer?.depth ?: 0) + 1

    /**
     * All that tells whether this run is under way. A field, so setting it takes no call, which a full stack would
     * fail: the run would count as under way for good.
     */
    @Volatile
    @JvmField
    var isOver: Boolean = false

    /** When a call first waited for this run in vain. */
    @Volatile
    var givenUpAt: TimeMark? = null

    val waiting = AtomicReference<List<ParkableThread>>(emptyList())

    fun includes(block: FieldsBlock): Boolean = this.block === block || outer?.includes(block) == true

    /** This run, or the innermost around it that is not over: a full stack can leave one that is on its thread. */
    fun orOuterUnderWay(): FieldsRun? = if (isOver) outer?.orOuterUnderWay() else this

    /** Whether this run hangs, or has so many waiting for it already that one more would only cost time. */
    fun isNoUseToAwait(): Boolean =
        givenUpAt?.let { it.elapsedNow() >= HANGS_AFTER } == true || waiting.load().size >= MAX_WAITING

    fun giveUp() {
        if (givenUpAt == null) givenUpAt = TimeSource.Monotonic.markNow()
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

/** Those of these runs that are not over; makes no list for none, as nearly every log call finds it. */
private fun List<FieldsRun>.underWay(): List<FieldsRun> =
    if (all { it.isOver }) emptyList() else filterNot { it.isOver }

/** How long one log call may still wait, for all of its blocks together. [onWait] runs before each wait. */
internal class FieldsWait(
    private var left: Duration,
    private val onWait: (() -> Unit)?,
) {
    /**
     * Waits until those of [runs] that are under way are over; false when one is not, which [onTimeUp] is told if this
     * waited for it. It does not when earlier blocks took all the time, or when waiting is of no use.
     */
    inline fun untilOver(runs: List<FieldsRun>, onTimeUp: () -> Unit): Boolean {
        val underWay = runs.underWay()
        if (underWay.isEmpty()) return true
        if (!left.isPositive() || underWay.any { it.isNoUseToAwait() }) return false
        onWait?.invoke()
        val start = TimeSource.Monotonic.markNow()
        val limit = start + left
        val late = underWay.firstOrNull { !it.awaitOver(limit) }
        left -= start.elapsedNow()
        if (late == null) return true
        late.giveUp()
        onTimeUp()
        return false
    }
}

private val skippedFields: Map<String, Any?> = mapOf("fields" to FIELDS_SKIPPED)

/** What stands in an entry for the fields that could not be read because of [thrown]. */
internal fun fieldsThrew(thrown: Throwable): Map<String, Any?> =
    mapOf("fields" to "<fields threw ${thrown::class.simpleName}>")
