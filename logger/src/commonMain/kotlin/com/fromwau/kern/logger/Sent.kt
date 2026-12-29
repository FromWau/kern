package com.fromwau.kern.logger

/**
 * How far a log call got in offering its entry to the sinks, in their order. An object of its own, since on the JVM a
 * full heap can end the methods that offer it, and all they know with them, once a queue has the entry. What changes is
 * read and set without a call, as there may be no room for one.
 *
 * @param writer the sink whose write logged the entry, which does not get it.
 */
internal expect class Sent(writer: InstalledSink?) {
    val writer: InstalledSink?

    /**
     * The place of the first sink that may still lack the entry; [SENT_TO_ALL] once none does, or once it is held. A
     * sink's queue moves it on as it takes the entry.
     */
    var next: Int

    /** The place of the first sink that takes the entry, set before it is offered to that. */
    var firstTaker: Int

    /** The [NoRoomCounts.cells] of the config the entry goes to. Null until the call offers it. */
    var cells: IntArray?

    /** The [SinkLevels.noRoomRow] of the entry in [cells]. */
    var row: Int

    /** The runner whose queue has the entry and whose worker is being woken for it; null once that has returned. */
    var waking: SinkRunner?
}

internal const val SENT_TO_ALL = Int.MAX_VALUE

/**
 * Runs [offer], which offers a held entry with this. Where that breaks off, counts the entry for the sinks still
 * without it, or throws where no sink has it yet, for the entry to stay held.
 */
internal inline fun Sent.offerHeld(offer: () -> Unit) {
    orWithoutRoom(
        call = offer,
        failed = { thrown ->
            noteLostWake()
            val known = cells
            if (known == null || next <= firstTaker) throw thrown
            if (next != SENT_TO_ALL) countNoRoom(known, row + next)
        },
    )
}

/** Has the next call wake the sink that the entry of this was queued for, where the wake ended without its `catch`. */
// Inline, as a full stack has no room for a call; there is one only after a dropped frame.
@Suppress("NOTHING_TO_INLINE")
internal inline fun Sent.noteLostWake() {
    val runner = waking
    if (runner != null) runner.wakeBrokeOff()
}

/** Runs [offer] of this for a caller that knows nothing of it, and where that throws does [noteLostWake] first. */
internal inline fun <T> Sent.notingLostWake(offer: () -> T): T = orWithoutRoom(
    call = offer,
    failed = { thrown ->
        noteLostWake()
        throw thrown
    },
)

/** Begins to offer the entry to the sinks whose [NoRoomCounts.cells] are [cells], where [row] is the entry's. */
internal fun Sent.startWith(cells: IntArray, row: Int) {
    next = 0
    firstTaker = SENT_TO_ALL
    this.row = row
    this.cells = cells
}
