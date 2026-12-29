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
    @JvmField
    val taking: Array<InstalledSink> = sinks.toTypedArray()

    private val levels = TagLevels(config.sinks.map { it.config })

    /** What log calls that find no room count their entries in while this is in force. */
    val noRoom: NoRoomCounts = levels.noRoom

    /** The least severe level any sink takes for any tag, so a call below it returns without a look at its tag. */
    @JvmField
    val lowest: Int = levels.leastSevere.lowest

    private val senders = AtomicInt(0)

    /**
     * One number: how many log calls had no room to [exit] and so are still among those sending. Two threads that count
     * at the same moment may count as one, and then this ends when its time is over.
     */
    val missedExits = IntArray(1)

    /** What to do once no log call sends through this any more; null until it is replaced, and once that is done. */
    private val atEnd = AtomicReference<(() -> Unit)?>(null)

    /** The one this replaced, until that has ended. */
    private val before = AtomicReference<Delivery?>(null)

    private val after = AtomicReference<Delivery?>(null)

    // What this was to do as it ended and found no room for, until finish has done it. A field, as there may be no room
    // for a call to note it either.
    @Volatile
    private var unfinished: (() -> Unit)? = null

    /** Whether it ended without room for what it was to do then, for [finish] to be called later. */
    val isUnfinished: Boolean
        get() = unfinished != null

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

    /** Throws only where it had no room to leave, for the caller to count in [missedExits]. */
    fun exit() {
        val left = senders.decrementAndFetch()
        // What it had no room to end ends with the time it has.
        if (left <= missedExits[0]) orWithoutRoom(call = { endIfDue() }, failed = {})
    }

    /** Keeps this from ending before [other], which it is to replace: a call may still send to its sinks there. */
    fun follow(other: Delivery) {
        before.store(other)
        other.after.store(this)
    }

    /**
     * Has [then] run once no log call sends through this or one before it, for [end] to be called at [by] where one
     * still does. A newer one is in force already. May be told again where it broke off before.
     */
    fun retire(by: TimeMark, then: () -> Unit) {
        if (ended.isCompleted) return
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
        atEnd.load() != null && senders.load() <= missedExits[0] && before.load()?.ended?.isCompleted != false

    /** Ends this if it is replaced, whatever calls still send through it, and then those that waited for it. */
    fun end() {
        // A loop, as a call that stood still for long may have thousands of them wait.
        var ending: Delivery? = this
        while (ending != null && ending.endAlone()) ending = ending.next?.takeIf { it.isDue() }
    }

    /** Does again what found no room as this ended. */
    fun finish() {
        val then = unfinished ?: return
        unfinished = null
        orWithoutRoom(
            call = {
                then()
                complete()
                val waiting = next
                if (waiting != null) waiting.endIfDue()
            },
            failed = { unfinished = then },
        )
    }

    /** False where it is in force, or has ended already. */
    private fun endAlone(): Boolean {
        if (atEnd.load() == null) return false
        val then = atEnd.exchange(null) ?: return false
        orWithoutRoom(
            call = {
                then()
                complete()
            },
            failed = {
                unfinished = then
                // Those after it must not wait for that, and an exit must not throw into a log call.
                orWithoutRoom(call = { complete() }, failed = {})
            },
        )
        return true
    }

    private fun complete() {
        // One that still sends may yet count an entry here.
        if (senders.load() <= missedExits[0]) noRoom.isFinal = true
        val _ = ended.complete()
        // It would keep the sinks of that in memory.
        before.store(null)
    }
}

/**
 * How far a log call got in offering its entry to the sinks, in their order. An object of its own, since on the JVM a
 * full heap can end the methods that offer it, and all they know with them, once a queue has the entry. The call takes
 * the arrays out before, as it may have no room for that later.
 *
 * @param writer the sink whose write logged the entry, which does not get it.
 */
internal class Sent(val writer: InstalledSink?) {
    /** Three numbers, by the constants of [At]: the first alone is what a sink's queue moves on. */
    val at = IntArray(At.COUNT).also { it[At.FIRST_TAKER] = Int.MAX_VALUE }

    /** One element: the [NoRoomCounts.cells] of the config the entry goes to. Null until the call offers it. */
    val cells = arrayOfNulls<IntArray>(1)

    object At {
        /** The place of the first sink that may still lack the entry; [ALL] once none does, or once it is held. */
        const val NEXT = 0

        /** The place of the first sink that takes the entry, set before it is offered to that. */
        const val FIRST_TAKER = 1

        /** The [SinkLevels.noRoomRow] of the entry in [cells]. */
        const val ROW = 2
        const val COUNT = 3

        const val ALL = Int.MAX_VALUE
    }

    /**
     * Runs [offer], which offers a held entry with this. Where that breaks off, counts the entry for the sinks still
     * without it, or throws where no sink has it yet, for the entry to stay held.
     */
    inline fun offerHeld(offer: () -> Unit) {
        // Looked up first, as there may be no room for a call once it broke off.
        val begun = cells
        val at = at
        orWithoutRoom(
            call = offer,
            failed = { thrown ->
                val known = begun[0]
                if (known == null || at[At.NEXT] <= at[At.FIRST_TAKER]) throw thrown
                if (at[At.NEXT] != At.ALL) countNoRoom(known, at[At.ROW] + at[At.NEXT])
            },
        )
    }

    /** Begins to offer the entry to the sinks whose [NoRoomCounts.cells] are [cells], where [row] is the entry's. */
    fun startWith(cells: IntArray, row: Int) {
        at[At.NEXT] = 0
        at[At.FIRST_TAKER] = Int.MAX_VALUE
        at[At.ROW] = row
        this.cells[0] = cells
    }
}
