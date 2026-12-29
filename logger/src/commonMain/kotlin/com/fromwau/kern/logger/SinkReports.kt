package com.fromwau.kern.logger

/** What to report of the [inAll] entries that a removed sink lost, now that it is [end]; null for nothing. */
internal fun lossAtEnd(end: Phase.Dead, inAll: Long, sends: Boolean): LossReport? = when (end) {
    is Phase.Dead.LetGo -> LossReport(
        LoggerReport.Loss.Abandoned(inAll),
        "was let go of in a ${nameOf(end.call, sends)} that does not return: ${entries(inAll)} lost",
    )
    is Phase.Dead.Unclosed -> LossReport(
        LoggerReport.Loss.Abandoned(inAll),
        "was let go of as its close could not be called: ${entries(inAll)} lost",
    )
    is Phase.Dead.Closed -> if (inAll == 0L) {
        null
    } else {
        LossReport(LoggerReport.Loss.Removed(inAll), "was removed and closed: ${entries(inAll)} lost in all")
    }
}

internal fun lossOfClose(dropped: Long): LossReport =
    LossReport(LoggerReport.Loss.CloseTimedOut(dropped), "dropped ${entries(dropped)}: a close ran out of time")

private fun nameOf(call: Call, sends: Boolean): String = when (call) {
    is Call.Close -> if (sends && !call.isMade[0]) "send" else "close"
    is Call.Write -> if (!call.batch.isTransformed) "transform" else if (sends) "send" else "write"
}
