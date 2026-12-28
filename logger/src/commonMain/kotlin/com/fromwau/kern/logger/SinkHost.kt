package com.fromwau.kern.logger

/**
 * What a [SinkRunner] needs of the logger its sink belongs to. None of it may throw, and none is called with a lock
 * held. All but [inside] tell the logger of something it may report, and may block as long as a report does.
 */
internal interface SinkHost {
    /**
     * Runs [call], which runs code of the app's for this sink, with this thread marked as being inside the sink: an
     * entry logged there does not come back to the sink, and a flush or close asked for there is refused.
     */
    fun <T> inside(call: () -> T): T

    /** The sink took entries. */
    fun wrote()

    /** A write or close failed with [error], as it threw [thrown] where that is not null. */
    fun failed(error: SinkError, thrown: Throwable?)

    /** The sink will never take entries it was given. */
    fun rejected(error: SinkError.Rejected)

    /** Entries were lost though no write failed. May come from a log call, on its thread. */
    fun lost(loss: LossReport)

    /** Something of the app's other than a write or close threw, as [message] says. Once for each kind of throw. */
    fun threw(message: String, thrown: Throwable)

    /** The removed sink is done or was let go of. What it lost in all does not change any more, but for late calls. */
    fun ended()
}
