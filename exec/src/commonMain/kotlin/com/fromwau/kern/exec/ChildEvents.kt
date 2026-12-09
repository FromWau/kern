package com.fromwau.kern.exec

import com.fromwau.kern.host.reportUncaught
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result

/**
 * The events the reader thread posts and [next] takes, behind one lock. Also hands the outcome of the start to the
 * thread waiting in `start`, and sends [stop]'s signals under the same lock, so none is sent after the reader let go
 * of the child with [release]. A [ChildEvent.Failed] is the last event: the child is then read and dropped, and let go
 * of as after [ChildEvent.Exited]. A throw on the reader or stdin thread is a bug in kern, which [crashed] reports.
 */
internal class ChildEvents(
    private val wake: Int,
    private val calls: ChildCalls,
    private val probe: ((ChildStep) -> Unit)? = null,
) {
    private val lock = ChildLock()
    private val queue = ArrayDeque<ChildEvent>()
    private var start: Result<Int, ExecError.StartError>? = null
    private var ended = false
    private var failed = false
    private var detached = false
    private var released = false
    private var finished = false
    private var exhausted = false
    private var crash: Throwable? = null
    private var stdinFailure: ExecError? = null

    fun started(pid: Int) = locked { start = Ok(pid) }

    /** Answers `start` with [failure] unless it was answered already, and ends the events. */
    fun startFailed(failure: Err<ExecError.StartError>) = locked {
        if (start == null) start = failure
        endLocked()
    }

    /**
     * Reports [bug], a throw on the reader or stdin thread, as uncaught at once, without ending the process. The first
     * is also recorded, for [awaitStart] and [next] to rethrow unchanged, and nothing is queued from then on.
     */
    fun crashed(bug: Throwable) {
        locked { if (crash == null) crash = bug }
        reportUncaught(bug)
    }

    /** Reports [again], thrown while cleaning up after [bug], and adds it to [bug] as suppressed for a later caller. */
    fun crashedAgain(bug: Throwable, again: Throwable) {
        bug.addSuppressed(again)
        if (again !== bug) reportUncaught(again)
    }

    /**
     * The outcome of the start, or the throw [crashed] recorded when the reader ended without one. A started child's
     * throw is left to [next], so the caller can still stop the child.
     */
    fun awaitStart(): Result<Int, ExecError.StartError> = locked {
        while (start == null && !ended) lock.await()
        start ?: throw checkNotNull(crash)
    }

    /** Queues [event] unless the events already ended, by [end], a [ChildEvent.Failed], [detach] or a crash. */
    fun post(event: ChildEvent) = locked {
        if (ended || failed || detached || crash != null) return@locked
        queue.addLast(event)
        failed = event is ChildEvent.Failed
    }

    /** The reader is done: nothing more comes. */
    fun end() = locked { endLocked() }

    /** Hands [error], from the thread writing stdin, to the reader: woken, it posts what the pipes hold, then it. */
    fun stdinFailed(error: ExecError) = locked {
        if (ended) return@locked
        stdinFailure = error
        wakeReader()
    }

    /** The error [stdinFailed] handed over, once. */
    fun takeStdinFailure(): ExecError? = locked { stdinFailure.also { stdinFailure = null } }

    fun next(): ChildEvent? = locked {
        while (queue.isEmpty() && !finished && !ended && !failed && !detached && crash == null) {
            lock.await()
        }
        if (detached) return@locked null
        crash?.let { throw it }
        val event = queue.removeFirstOrNull()
        // Asked past the end: the reader may let go of the child.
        if (event == null) exhausted = true
        event
    }

    /**
     * Waits, on the reader thread once it posted the last event, until [next] was asked past the end or the child
     * was detached: until then [stop] still reaches the group, whatever the child left running.
     */
    fun awaitLetGo() = locked {
        finished = true
        // Before waiting: a next already waiting for an event is woken only by this.
        lock.signalAll()
        while (!exhausted && !detached && crash == null) lock.await()
    }

    /**
     * Sends [signal] to the process group [pid] leads. Sends nothing once the child was [release]d: its pid may then
     * lead another process's group.
     */
    fun stop(pid: Int, signal: Signal): EmptyResult<ExecError> = locked {
        if (released) return@locked Ok(Unit)
        reached(ChildStep.Stop)
        stopResult(pid, calls.kill(-pid, signal.number))
    }

    fun reached(step: ChildStep) {
        probe?.invoke(step)
    }

    /** The child is about to be reaped: [stop] sends nothing from then on. */
    fun release() = locked { released = true }

    fun detach() = locked {
        detached = true
        queue.clear()
        if (!ended) wakeReader()
    }

    /** Makes the reader's poll return; a failed wake only delays it, since the reader looks again once it is done. */
    private fun wakeReader() {
        reached(ChildStep.Wake)
        calls.wake(wake)
    }

    private fun endLocked() {
        if (ended) return
        ended = true
        calls.close(wake)
    }

    /** Runs [block] under the lock, then wakes every waiter, since most callers change what they wait for. */
    private inline fun <T> locked(block: () -> T): T {
        lock.lock()
        try {
            return block()
        } finally {
            lock.signalAll()
            lock.unlock()
        }
    }
}
