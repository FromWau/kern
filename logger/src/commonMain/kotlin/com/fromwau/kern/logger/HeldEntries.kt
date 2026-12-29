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
 * @param offer offers a held entry to the sinks in force. Runs under [lock].
 */
internal class HeldEntries(
    private val lock: Lock,
    private val offer: (LogEntry, Sent) -> Unit,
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

    /** Holds [entry] for every sink but the one that logged it. Returns whether the oldest gave way for it. */
    fun add(entry: LogEntry, sent: Sent): Boolean {
        val isFull = heldCount == MAX_HELD
        val fromThisHold = droppedFromThisHold + (if (isFull) 1 else 0)
        val fromHolds = droppedFromHolds + (if (isFull) 1 else 0)
        val added = Held(entry, sent.writer)
        // Plain fields from here on, as nothing may fail once one of them has changed.
        val last = lastHeld
        if (last == null) firstHeld = added else last.next = added
        lastHeld = added
        if (isFull) firstHeld = firstHeld?.next else heldCount++
        droppedFromThisHold = fromThisHold
        droppedFromHolds = fromHolds
        sent.next = SENT_TO_ALL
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
            replay(Held(internalEntry(LogLevel.WARN, message), writer = null))
            droppedFromThisHold = none
        }
        // One by one, so where this breaks off the next flush or close goes on from there.
        while (true) {
            val first = firstHeld ?: break
            replay(first)
            firstHeld = first.next
            heldCount--
        }
        lastHeld = null
    }

    /** Offers one held entry, where no call waits for room. Throws where no sink got it. */
    private fun replay(held: Held) {
        val sent = Sent(held.writer)
        sent.offerHeld { offer(held.entry, sent) }
    }

    private class Held(val entry: LogEntry, val writer: InstalledSink?) {
        /** The one held right after it. */
        var next: Held? = null
    }
}
