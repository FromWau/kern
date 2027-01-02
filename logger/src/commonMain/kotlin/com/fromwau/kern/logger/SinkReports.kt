package com.fromwau.kern.logger

/**
 * What to report of the [inAll] entries that a removed sink lost, now that it is [end]; null for nothing.
 *
 * @param inAll null where nobody can say how many.
 * @param hadNoRoom whether it may have lost more.
 */
internal fun lossAtEnd(end: Phase.Dead, inAll: Long?, hadNoRoom: Boolean, sends: Boolean): LossReport? = when (end) {
    is Phase.Dead.LetGo -> LossReport(
        LoggerReport.Loss.Abandoned(inAll, hadNoRoom),
        "was let go of in a ${nameOf(end.call, sends)} that does not return: " +
            lostText(inAll, hadNoRoom, counted = "lost"),
    )
    is Phase.Dead.Closed -> if (inAll == 0L && !hadNoRoom) {
        null
    } else {
        LossReport(
            LoggerReport.Loss.Removed(inAll, hadNoRoom),
            "was removed and closed: ${lostText(inAll, hadNoRoom, counted = "lost in all")}",
        )
    }
}

private fun lostText(count: Long?, hadNoRoom: Boolean, counted: String): String = when {
    count == null -> "entries lost, and nobody can say how many, as $WAS_FULL"
    !hadNoRoom -> "${entries(count)} $counted"
    count == 0L -> "entries may be lost, as $WAS_FULL"
    else -> "${entries(count)} $counted, and maybe more, as $WAS_FULL"
}

/** @param dropped how many entries the close gave up on; null where nobody can say. */
internal fun lossOfClose(dropped: Long?): LossReport = LossReport(
    LoggerReport.Loss.CloseTimedOut(dropped),
    "dropped ${dropped?.let(::entries) ?: "entries"}: a close ran out of time",
)

private fun nameOf(call: Call, sends: Boolean): String = when (call) {
    is Call.Close -> if (sends && !call.isReached) "send" else "close"
    is Call.Write -> if (!call.batch.isTransformed) "transform" else if (sends) "send" else "write"
}
