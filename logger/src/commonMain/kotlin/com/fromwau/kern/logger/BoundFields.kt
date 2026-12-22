@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.fetchAndUpdate
import kotlin.concurrent.atomics.update
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** What an entry has under `fields` in place of those of a block that was running already. */
internal const val FIELDS_SKIPPED = "<fields skipped, their block was running already>"

/** How many blocks may run inside each other on one thread, for blocks that make new loggers without end. */
internal const val MAX_NESTED_RUNS = 4

/** How often a call looks for a free block before it parks its thread: most blocks return sooner than a park does. */
private const val SPINS = 200

/** How long a call waits for one run at a time, so a pause of the whole program costs it one such wait and not all. */
private val WAIT: Duration = 10.milliseconds

/** After so many waits for one and the same run a call takes it to be stuck. */
private const val MAX_WAITS = 10

/** The blocks given to [TaggedLogger.fields], the first call's first. */
internal class BoundFields(private val blocks: List<FieldsBlock>) {
    operator fun plus(block: () -> Map<String, Any?>): BoundFields = BoundFields(blocks + FieldsBlock(block))

    /**
     * What each block returns for one entry, and then [own], a later value of a key replacing an earlier one. A block
     * that throws or is skipped leaves a placeholder. [onThrow] is told the first throw of each class from a block, and
     * [onStuck] the first time a block is skipped because another thread did not get out of it.
     */
    inline fun with(
        own: Map<String, Any?>,
        onThrow: (Throwable) -> Unit,
        onStuck: () -> Unit,
    ): Map<String, Any?> {
        val all = mutableMapOf<String, Any?>()
        for (block in blocks) {
            try {
                if (!block.addTo(all, onStuck)) all += skippedFields
            } catch (e: Throwable) {
                if (block.isNewThrow(e)) onThrow(e)
                all += fieldsThrew(e)
            }
        }
        all.putAll(own)
        return all
    }
}

/**
 * One block of [TaggedLogger.fields], run by one thread at a time. A block may wait for a thread that logs through the
 * same logger. Were it to run there too, it would wait again and take one more thread each time, and no count of runs
 * is low enough for a pool of one thread. Whether a run waits for the calling thread cannot be seen, so a call waits
 * for the run under way, which is over in no time for a block that only reads, and is skipped when it is not.
 */
internal class FieldsBlock(private val read: () -> Map<String, Any?>) {
    // The number of the run under way, or 0.
    private val running = AtomicLong(0)
    private val lastRun = AtomicLong(0)

    // The last run a call gave up on, so no other call waits for it.
    private val stuck = AtomicLong(0)
    private val wasStuck = AtomicBoolean(false)
    private val waiting = AtomicReference<List<ParkableThread>>(emptyList())
    private val thrown = AtomicReference<Set<KClass<*>>>(emptySet())

    /** Adds what the block returns to [all]; false when it is skipped. */
    inline fun addTo(
        all: MutableMap<String, Any?>,
        onStuck: () -> Unit,
    ): Boolean {
        val outer = fieldsRun
        if (outer != null && (outer.depth == MAX_NESTED_RUNS || outer.includes(this))) return false
        if (!begin()) {
            if (wasStuck.compareAndSet(expectedValue = false, newValue = true)) onStuck()
            return false
        }
        fieldsRun = FieldsRun(this, outer)
        try {
            all.putAll(read())
        } finally {
            fieldsRun = outer
            end()
        }
        return true
    }

    /** Whether no throw of [e]'s class came from this block before, for at most [MAX_THROW_REPORTS] classes. */
    fun isNewThrow(e: Throwable): Boolean {
        val before = thrown.fetchAndUpdate { if (it.size < MAX_THROW_REPORTS) it + e::class else it }
        return before.size < MAX_THROW_REPORTS && e::class !in before
    }

    /** Begins a run once no other is under way; false when one is stuck. */
    private fun begin(): Boolean {
        repeat(SPINS) { if (tryBegin()) return true }
        val thread = currentParkableThread()
        waiting.update { it + thread }
        try {
            return beginAfterWait(thread)
        } finally {
            waiting.update { it - thread }
        }
    }

    private fun beginAfterWait(thread: ParkableThread): Boolean {
        val maxWaits = if (wasStuck.load()) 1 else MAX_WAITS
        var waits = 0
        while (true) {
            val run = running.load()
            if (run == 0L) {
                if (tryBegin()) return true
                waits = 0
                continue
            }
            if (run == stuck.load()) return false
            parkUntil(thread, TimeSource.Monotonic.markNow() + WAIT) { running.load() != run }
            if (running.load() != run) {
                waits = 0
            } else if (++waits == maxWaits) {
                stuck.store(run)
            }
        }
    }

    private fun tryBegin(): Boolean =
        running.load() == 0L && running.compareAndSet(expectedValue = 0L, newValue = lastRun.addAndFetch(1))

    private fun end() {
        running.store(0L)
        waiting.load().firstOrNull()?.unpark()
    }
}

/** A run of [block] on this thread, inside that of [outer]. */
internal class FieldsRun(
    private val block: FieldsBlock,
    private val outer: FieldsRun?,
) {
    val depth: Int = (outer?.depth ?: 0) + 1

    fun includes(block: FieldsBlock): Boolean = this.block === block || outer?.includes(block) == true
}

private val skippedFields: Map<String, Any?> = mapOf("fields" to FIELDS_SKIPPED)

/** What stands in an entry for the fields that could not be read because of [thrown]. */
internal fun fieldsThrew(thrown: Throwable): Map<String, Any?> =
    mapOf("fields" to "<fields threw ${thrown::class.simpleName}>")
