package com.fromwau.kern.logger

/** Where an [InstalledSink] is in its life, as [InstalledSink.state] shows it. */
public sealed interface SinkState {
    /** In its logger's config, taking entries. */
    public data object Active : SinkState

    /**
     * Removed from the config, still writing what it had queued, and then closing. Until it is done, [Logger.configure]
     * refuses to add the same sink again, with [ConfigError.StillInUse].
     */
    public data object Draining : SinkState

    /** Removed for good. The same sink added again gets a new handle, once [Logger.configure] accepts it. */
    public sealed interface Done : SinkState {
        /** Done writing and closed. */
        public data object Closed : Done

        /**
         * A call into it did not return in the time a removed sink has, so the logger let go of it, and what it held is
         * lost. Once the call returns, the sink is closed, unless that call was its close. [Logger.configure] refuses
         * to add the same sink again until the call, and the close after it, have returned or can never return.
         *
         * Also a sink whose close could not even be called, for want of memory or stack: it was never closed.
         */
        public data object Abandoned : Done
    }
}
