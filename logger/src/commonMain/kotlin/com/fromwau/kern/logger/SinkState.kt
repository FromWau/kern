package com.fromwau.kern.logger

/** Where an [InstalledSink] is in its life, as [InstalledSink.state] shows it. */
public sealed interface SinkState {
    /** In its logger's config, taking entries. */
    public data object Active : SinkState

    /**
     * Removed from the config, still writing what it had queued. Added back now, it is Active again, unless its last
     * close has begun: then the sink gets a new handle.
     */
    public data object Draining : SinkState

    /** Removed for good: adding the sink back gives it a new handle. */
    public sealed interface Done : SinkState {
        /** Done writing and closed. */
        public data object Closed : Done

        /** One call into it ran five seconds without returning, so the logger let go of it; what it held is lost. */
        public data object Abandoned : Done
    }
}
