package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.text.InternalKernApi

/**
 * A [LogSink] that takes several queued entries in one call. Its worker hands it whatever is waiting, up to 256
 * entries, and a single entry as soon as it arrives; a sink that is not a [BatchSink] gets one [write] per entry.
 */
@InternalKernApi
public interface BatchSink : LogSink {
    /**
     * Writes [entries] in order. An error fails them all: the sink's [onFailure] retries or drops them together, and
     * [SinkError.Rejected] drops them all, or those it names.
     */
    public fun writeBatch(entries: List<LogEntry>, config: SinkConfig): EmptyResult<SinkError>

    /**
     * Says [entries], which [write] or [writeBatch] failed on or the worker stopped waiting for, are never handed over
     * again; a sink that remembered part of them for a retry forgets them here. The worker calls it as it calls
     * [writeBatch], never during another call. A throw from it is caught, and the first of each exception class is
     * logged with its stack trace. It comes after the entries are counted as dropped, so a flush or close that dropped
     * them may return before it. It must not block: a removed sink whose write hangs is let go of, one that hangs here
     * is not. A caller of [writeBatch] other than the worker calls it for a failed batch it stops retrying.
     */
    public fun givenUp(entries: List<LogEntry>) {}
}
