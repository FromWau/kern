@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.plusAssign
import kotlin.jvm.JvmField
import kotlin.time.TimeMark
import kotlinx.coroutines.CompletableJob
import kotlinx.coroutines.Job

/**
 * One [config] in force with the handle of each of its sinks, and how many log calls are still sending to them. Once
 * another config replaces it, the last of those calls ends it, so that a removed sink gets their entries too.
 */
internal class Delivery(
    val config: LoggerConfig,
    val sinks: List<InstalledSink>,
) {
    // Fields, as a log call that found the stack full reads them.
    @JvmField
    val taking: Array<InstalledSink> = sinks.toTypedArray()

    private val levels = SinkLevels(IntArray(sinks.size) { config.sinks[it].config.level.severity })

    /** Null when no sink has a level for a tag, which spares each log call the look at its tag. */
    private val byTag = config.sinks
        .map { it.config }
        .let { configs -> if (configs.any { it.tags.isNotEmpty() }) TagLevels(configs) else null }

    /** The least severe level each sink takes for any tag, for a failed call with no room to look at its tag. */
    @JvmField
    val allLevels: SinkLevels = byTag?.leastSevere ?: levels

    /** The least severe level any sink takes for any tag, so a call below it returns without a look at its tag. */
    @JvmField
    val lowest: Int = allLevels.lowest

    private val senders = AtomicInt(0)

    /** What to do once no log call sends through this any more; null until it is replaced, and once that is done. */
    private val atEnd = AtomicReference<(() -> Unit)?>(null)

    /** The one this replaced, until that has ended. */
    private val before = AtomicReference<Delivery?>(null)

    private val after = AtomicReference<Delivery?>(null)

    /** The one that replaced this; null while it is in force. */
    val next: Delivery?
        get() = after.load()

    /** When this ends though a log call still sends through it; null while it is in force. */
    @Volatile
    var endBy: TimeMark? = null
        private set

    /** Completes as this ends. */
    val ended: CompletableJob = Job()

    /** The least severe level each sink takes for [tag]. */
    fun levelsOf(tag: String): SinkLevels = byTag?.of(tag) ?: levels

    /** Runs [block] for every sink whose level in [levels] takes [severity], with its place in [taking]. */
    inline fun forEachTaking(
        severity: Int,
        levels: SinkLevels,
        block: (Int, InstalledSink) -> Unit,
    ) {
        var index = 0
        while (index < taking.size) {
            if (severity >= levels.severities[index]) block(index, taking[index])
            index++
        }
    }

    /**
     * Counts an entry of [severity] that a log call had no room for, for each sink from the place [first] on that takes
     * it by [levels], but for [writer].
     */
    // Inline and of fields alone, as a full stack has no room for a call.
    @Suppress("NOTHING_TO_INLINE")
    inline fun countNoRoom(
        severity: Int,
        levels: SinkLevels,
        first: Int = 0,
        writer: InstalledSink? = null,
    ) {
        var index = first
        while (index < taking.size) {
            val sink = taking[index]
            if (sink !== writer && severity >= levels.severities[index]) sink.runner.noRoom++
            index++
        }
    }

    fun enter() {
        senders += 1
    }

    fun exit() {
        if (senders.decrementAndFetch() == 0) endIfDue()
    }

    /** Keeps this from ending before [other], which it is to replace: a call may still send to its sinks there. */
    fun follow(other: Delivery) {
        before.store(other)
        other.after.store(this)
    }

    /**
     * Has [then] run once no log call sends through this or one before it, for [end] to be called at [by] where one
     * still does. A newer one is in force already.
     */
    fun retire(by: TimeMark, then: () -> Unit) {
        endBy = by
        atEnd.store(then)
        endIfDue()
    }

    /** Whether this waits for log calls of its own, and not for one that it replaced, which ends before it. */
    // Read after endBy is set, while whoever ended the one before reads endBy after that: one of them sees the other.
    val isFirstOfWaiting: Boolean
        get() = !ended.isCompleted && before.load()?.ended?.isCompleted != false

    private fun endIfDue() {
        if (isDue()) end()
    }

    // Read after atEnd is set and after the one before has ended: whoever comes last of the three finds it due.
    private fun isDue(): Boolean =
        atEnd.load() != null && senders.load() <= 0 && before.load()?.ended?.isCompleted != false

    /** Ends this if it is replaced, whatever calls still send through it, and then those that waited for it. */
    fun end() {
        // A loop, as a call that stood still for long may have thousands of them wait.
        var ending: Delivery? = this
        while (ending != null && ending.endAlone()) ending = ending.next?.takeIf { it.isDue() }
    }

    /** False where it is in force, or has ended already. */
    private fun endAlone(): Boolean {
        if (atEnd.load() == null) return false
        val then = atEnd.exchange(null) ?: return false
        try {
            then()
        } catch (_: Throwable) {
            // No room. Those after it must not wait for ever, and an exit must not throw into a log call.
        }
        val _ = ended.complete()
        // It would keep the sinks of that in memory.
        before.store(null)
        return true
    }
}

/**
 * How far a log call got in offering its entry to the sinks of [list], in their order. An object of its own, since on
 * the JVM a full heap can end the methods that offer it, and all they know with them, once a queue has the entry.
 *
 * @param writer the sink whose write logged the entry, which does not get it.
 */
internal class Sent(
    @JvmField
    val writer: InstalledSink?,
) {
    // Fields, as a full stack has no room for a call.
    /** Null until the call begins to offer. */
    @JvmField
    var list: Delivery? = null

    /** The least severe level each sink of [list] takes for the entry's tag. */
    @JvmField
    var levels: SinkLevels? = null

    /** The first sink that may still lack the entry, past all of them once it is held. Its queue moves this on. */
    @JvmField
    var next: Int = 0

    fun startWith(list: Delivery, levels: SinkLevels) {
        next = 0
        this.levels = levels
        this.list = list
    }
}
