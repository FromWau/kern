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
 *
 * @param behind notes that this found no room for something as it ended, for [retire] to be told again.
 */
internal class Delivery(
    val config: LoggerConfig,
    val sinks: List<InstalledSink>,
    private val behind: Behind = Behind(),
) {
    @JvmField
    val taking: Array<InstalledSink> = sinks.toTypedArray()

    private val levels = TagLevels(config.sinks.map { it.config })

    /** What log calls that find no room count their entries in while this is in force. */
    val noRoom: NoRoomCounts = levels.noRoom

    /** The least severe level any sink takes for any tag, so a call below it returns without a look at its tag. */
    @JvmField
    val lowest: Int = levels.leastSevere.lowest

    private val senders = AtomicInt(0)

    /** What to do once no log call sends through this any more; null until it is replaced. */
    @Volatile
    private var atEnd: (() -> Unit)? = null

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
    fun levelsOf(tag: String): SinkLevels = levels.of(tag)

    /** The place of [sink] in [taking]; -1 for none, or where it is not in there. */
    fun placeOf(sink: InstalledSink?): Int {
        if (sink == null) return -1
        var index = taking.size - 1
        while (index >= 0 && taking[index] !== sink) index--
        return index
    }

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

    fun enter() {
        senders += 1
    }

    /** One that finds no room for this is still among those sending, and what it leaves ends when its time is over. */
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
     * still does. A newer one is in force already. May be told again, and [then] may run again.
     */
    fun retire(by: TimeMark, then: () -> Unit) {
        if (ended.isCompleted) return
        endBy = by
        atEnd = then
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
        atEnd != null && senders.load() == 0 && before.load()?.ended?.isCompleted != false

    /** Ends this if it is replaced, whatever calls still send through it, and then those that waited for it. */
    fun end() {
        // A loop, as a call that stood still for long may have thousands of them wait.
        var ending: Delivery? = this
        while (ending != null && ending.endAlone()) ending = ending.next?.takeIf { it.isDue() }
    }

    /** False where it is in force, or has ended already. */
    private fun endAlone(): Boolean {
        val then = atEnd
        if (then == null || ended.isCompleted) return false
        // Those after it must not wait for what it had no room for, and an exit must not throw into a log call.
        orWithoutRoom(call = then, failed = { behind.isAny = true })
        orWithoutRoom(call = { complete() }, failed = { behind.isAny = true })
        return true
    }

    private fun complete() {
        // One that still sends may yet count an entry here.
        if (senders.load() == 0) noRoom.isFinal = true
        val _ = ended.complete()
        // It would keep the sinks of that in memory.
        before.store(null)
    }
}
