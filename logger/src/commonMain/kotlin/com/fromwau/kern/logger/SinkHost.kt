package com.fromwau.kern.logger

/**
 * What a [SinkRunner] needs of the logger its sink belongs to. None of it may throw, and none is called with a lock
 * held. All but [inside] and [stepping] tell the logger of something it may report, and may block as long as a report
 * does.
 */
internal interface SinkHost {
    /**
     * Runs [call], which runs code of the app's for this sink, with this thread marked as being inside the sink: an
     * entry logged there does not come back to the sink, and a flush or close asked for there is refused.
     */
    fun <T> inside(call: () -> T): T

    /**
     * Runs [step], a part of the runner's own that may run code of the app's, such as a collector of a flow it updates,
     * where a flush or close would wait for the runner itself: one asked for there is refused as in [inside]. An entry
     * logged there does come to the sink.
     */
    fun <T> stepping(step: () -> T): T

    /** The sink took entries. */
    fun wrote()

    /** A write or close failed with [error], as it threw [thrown] where that is not null. */
    fun failed(error: SinkError, thrown: Throwable?)

    /** The sink will never take entries it was given. */
    fun rejected(error: SinkError.Rejected)

    /** Entries were lost though no write failed. May come from a log call, on its thread. */
    fun lost(loss: LossReport)

    /** Entries were dropped since this or [lost] was last called, as the runner has just seen. */
    fun dropped()

    /** Something of the app's other than a write or close threw, as [message] says. Once for each kind of throw. */
    fun threw(message: String, thrown: Throwable)

    /** The removed sink is done or was let go of. What it lost in all does not change any more, but for late calls. */
    fun ended()
}
