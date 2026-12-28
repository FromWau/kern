@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.updateAndFetch
import kotlin.jvm.JvmField
import kotlin.reflect.KClass

/** What an entry has under `fields` in place of those of a block that was running already. */
internal const val FIELDS_SKIPPED = "<fields skipped, their block was running already>"

/** How many blocks may run inside each other on one thread, for blocks that make new loggers without end. */
internal const val MAX_NESTED_RUNS = 4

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
     * throws or is skipped leaves a placeholder. [onThrow] is told the first throw of each class from a block.
     */
    inline fun with(
        own: Map<String, Any?>,
        onThrow: (Throwable) -> Unit,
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
                if (!block.addTo(all)) all += skippedFields()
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
 * One block of [TaggedLogger.fields], run on each thread that logs, by several at the same time. On one thread it does
 * not run inside itself, as a block that logs through its own logger would otherwise never end.
 */
internal class FieldsBlock(private val read: FieldsScope.() -> Unit) : FieldsPart {
    private val reports = AtomicReference<Map<KClass<*>, ThrowReport>>(emptyMap())

    /** Adds the fields of the block to [all], none when it throws; false when it is skipped. */
    fun addTo(all: MutableMap<String, Any?>): Boolean {
        val outer = fieldsRun?.orOuterUnderWay()
        if (outer != null && (outer.depth == MAX_NESTED_RUNS || outer.includes(this))) return false
        val run = FieldsRun(this, outer)
        try {
            fieldsRun = run
            val scope = FieldsScope()
            scope.read()
            all.putAll(scope.added)
        } finally {
            run.isOver = true
            fieldsRun = outer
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
     * Set as the run ends, by itself and without a call: a full stack may have no room to take the run off its thread,
     * whose blocks would otherwise be skipped for good.
     */
    @JvmField
    var isOver: Boolean = false

    fun includes(block: FieldsBlock): Boolean = this.block === block || outer?.includes(block) == true

    /** This run, or the innermost around it that is not over: a full stack can leave one that is on its thread. */
    fun orOuterUnderWay(): FieldsRun? = if (isOver) outer?.orOuterUnderWay() else this
}

// Made at each use, as this file must have no initializer: it loads when a block throws, which may be on a full heap.
private fun skippedFields(): Map<String, Any?> = mapOf("fields" to FIELDS_SKIPPED)

/** What stands in an entry for the fields that could not be read because of [thrown]. */
internal fun fieldsThrew(thrown: Throwable): Map<String, Any?> =
    mapOf("fields" to "<fields threw ${thrown.className}>")
