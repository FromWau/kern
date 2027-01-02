package com.fromwau.kern.logger

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** How many entries [Logger.holdUntilConfigured] holds; past that the oldest give way. */
private const val MAX_HELD = 1024

/**
 * The entries logged during a hold, kept for the replay that ends it, and how many gave way to newer ones. Whether a
 * hold is on is the logger's to know, as every log call looks at that.
 *
 * @param lock the logger's. It guards all of this, and [add] and [replayAll] are to be called under it.
 * @param offer offers a held entry to the sinks in force, and throws where none of them got it. Runs under [lock].
 */
internal class HeldEntries(
    private val lock: Lock,
    private val offer: (LogEntry, writer: InstalledSink?) -> Unit,
) {
    // The entries held, oldest first. Linked by plain fields, so that one is in or out in one step: an ArrayDeque that
    // finds no room halfway is broken for good.
    private var firstHeld: Held? = null
    private var lastHeld: Held? = null
    private var heldCount = 0
    private var droppedFromThisHold = 0L
    private var droppedFromHolds = 0L

    private val publishedDropped = MutableStateFlow(0L)

    /** How many entries gave way in all holds, as [showDropped] last saw it. */
    val dropped: StateFlow<Long> = publishedDropped

    /**
     * Holds [entry] for every sink but [writer], which logged it. Returns whether the oldest gave way for it.
     *
     * @param at the numbers of the log call's [Owed].
     */
    fun add(entry: LogEntry, writer: InstalledSink?, at: IntArray): Boolean {
        val isFull = heldCount == MAX_HELD
        val count = if (isFull) heldCount else heldCount + 1
        val fromThisHold = droppedFromThisHold + (if (isFull) 1 else 0)
        val fromHolds = droppedFromHolds + (if (isFull) 1 else 0)
        val added = Held(entry, writer)
        val oldest = firstHeld
        // None where a replay broke off at its very end.
        val last = if (oldest == null) null else lastHeld
        val first = if (oldest == null) added else if (isFull) oldest.next else oldest
        if (last != null) last.next = added
        // Plain fields from here on, as nothing may fail once one of them has changed. No branch either, as a full JVM
        // heap can end this at one not taken before.
        firstHeld = first
        lastHeld = added
        heldCount = count
        at[0] = OWED_TO_NONE
        droppedFromThisHold = fromThisHold
        droppedFromHolds = fromHolds
        return isFull
    }

    /** Has [dropped] show what gave way. Not under [lock], as it resumes the collectors of the app. */
    fun showDropped() = publishedDropped.update { lock.withLock { droppedFromHolds } }

    /** Offers every entry held, after a warning if some gave way. Throws where it breaks off, to be called again. */
    fun replayAll() {
        val none = 0L
        val dropped = droppedFromThisHold
        if (dropped > none) {
            val message = "dropped the $dropped oldest held entries: more than $MAX_HELD were held"
            offer(internalEntry(LogLevel.WARN, message), null)
            droppedFromThisHold = none
        }
        // One by one, so where this breaks off the next flush or close goes on from there.
        while (true) {
            val first = firstHeld ?: break
            offer(first.entry, first.writer)
            firstHeld = first.next
            heldCount--
        }
        lastHeld = null
    }

    private class Held(val entry: LogEntry, val writer: InstalledSink?) {
        /** The one held right after it. */
        var next: Held? = null
    }
}
