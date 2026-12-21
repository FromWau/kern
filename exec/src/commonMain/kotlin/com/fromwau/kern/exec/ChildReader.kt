package com.fromwau.kern.exec

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.Utf8Stream

/** A started child's [pid], and the [pidfd] it opened on itself before running its program, or -1 where none. */
internal data class Spawned(val pid: Int, val pidfd: Int)

/** The descriptors a start opens; each is -1 once closed or handed to the thread that owns it. */
internal class StartFds(private val calls: ChildCalls) {
    var stdinChild = -1
    var stdinWriter = -1
    var stdoutRead = -1
    var stdoutChild = -1
    var stderrRead = -1
    var stderrChild = -1
    var wake = -1

    /** Holds the [ends] opened for [stream]. */
    fun keep(
        stream: StandardStream,
        ends: StreamEnds,
    ) {
        when (stream) {
            StandardStream.Stdin -> {
                stdinChild = ends.child
                stdinWriter = ends.parent
            }
            StandardStream.Stdout -> {
                stdoutChild = ends.child
                stdoutRead = ends.parent
            }
            StandardStream.Stderr -> {
                stderrChild = ends.child
                stderrRead = ends.parent
            }
        }
    }

    fun closeChildEnds() {
        calls.close(stdinChild.also { stdinChild = -1 })
        calls.close(stdoutChild.also { stdoutChild = -1 })
        calls.close(stderrChild.also { stderrChild = -1 })
    }

    fun closeReadEnds() {
        calls.close(stdoutRead.also { stdoutRead = -1 })
        calls.close(stderrRead.also { stderrRead = -1 })
    }

    fun closeAll() {
        closeChildEnds()
        closeReadEnds()
        calls.close(stdinWriter.also { stdinWriter = -1 })
        calls.close(wake.also { wake = -1 })
    }

    fun failed(error: ExecError.StartError): Err<ExecError.StartError> {
        closeAll()
        return Err(error)
    }
}

/**
 * Runs on the reader thread: starts the child with [spawn], hands the outcome to `start`, then reads the child to its
 * end with [calls]. A throw is a bug in kern, [ChildEvents.crashed]; the descriptors are still closed and the child
 * still reaped.
 */
internal fun spawnAndRead(
    fds: StartFds,
    events: ChildEvents,
    calls: ChildCalls,
    spawn: () -> Result<Spawned, ExecError.StartError>,
) {
    var pid = -1
    var pidfd = -1
    var reader: ChildReader? = null
    try {
        events.reached(ChildStep.Spawn)
        val spawned = spawn()
        fds.closeChildEnds()
        when (spawned) {
            is Err -> {
                fds.closeReadEnds()
                events.startFailed(spawned)
            }
            is Ok -> {
                pid = spawned.value.pid
                pidfd = spawned.value.pidfd
                events.started(pid)
                events.reached(ChildStep.Started)
                ChildReader(calls, events, pid, pidfd, fds.stdoutRead, fds.stderrRead, fds.wake)
                    .also { reader = it }
                    .run()
            }
        }
    } catch (bug: Throwable) {
        // In a finally, as a throw from the uncaught exception handler leaves the child to clean up all the same.
        try {
            events.crashed(bug)
        } finally {
            // A reader lets go of the child even when it throws.
            if (reader == null) {
                calls.close(pidfd)
                fds.closeChildEnds()
                // Nothing reads the pipes: a child that writes gets SIGPIPE instead of blocking forever.
                fds.closeReadEnds()
                if (pid >= 0) {
                    try {
                        reapWhenEnded(pid, events, calls)
                    } catch (again: Throwable) {
                        try {
                            events.crashedAgain(bug, again)
                        } finally {
                            reapWhenEnded(pid, events, calls, probed = false)
                        }
                    }
                }
            }
        }
    } finally {
        events.end()
    }
}

/**
 * Waits for the child to end without a reader, then reaps it so it leaves no zombie. `stop` reaches it until it ended
 * and is shut off before the reap, so it never signals another process that got the same number. Without [probed] it
 * passes no [ChildStep], so it reaps a child after a throw at one of them.
 */
private fun reapWhenEnded(
    pid: Int,
    events: ChildEvents,
    calls: ChildCalls,
    probed: Boolean = true,
) {
    fun waitFor(keep: Boolean): Waited {
        if (probed) events.reached(ChildStep.Wait)
        return calls.awaitChild(pidfd = -1, pid, keep)
    }
    val ended = waitFor(keep = true)
    events.release()
    if (ended is Waited.Ended) {
        val _ = waitFor(keep = false)
    }
}

/** One of the child's output pipes, read non-blocking; its fd is -1 once it reached end of file. */
private class OutputPipe(var fd: Int, val stream: ChildStream) {
    val decoder = Utf8Stream()
    val isOpen: Boolean get() = fd >= 0

    /** The fd, for the caller to close; the pipe counts as closed from now on. */
    fun takeFd(): Int = fd.also { fd = -1 }
}

/**
 * Reads the child's output and waits for its exit in one `poll` loop, so whatever the child wrote before it ended
 * is read and posted before [ChildEvent.Exited]. The exited child is reaped only once its output closed and its
 * events were read past the end, or it was detached: until then its pid, which is its process group's id, cannot be
 * reused, so `stop` reaches the whole group and never someone else's.
 * Owns and closes every descriptor it is given.
 */
private class ChildReader(
    private val calls: ChildCalls,
    private val events: ChildEvents,
    private val pid: Int,
    private var pidfd: Int,
    stdout: Int,
    stderr: Int,
    private val wake: Int,
) {
    private val pipes = listOf(OutputPipe(stdout, ChildStream.Stdout), OutputPipe(stderr, ChildStream.Stderr))
    private val buffer = ByteArray(READ_SIZE)
    private var exited = false
    private var held = false
    private var outputClosed = false

    /**
     * Reads to the end, then lets go of the child. A throw is a bug in kern, [ChildEvents.crashed]; the descriptors are
     * still closed and the child still reaped, a throw while letting go of it reported too.
     */
    fun run() {
        try {
            while (!exited || !outputClosed) {
                if (!outputClosed && pipes.none { it.isOpen }) {
                    events.post(ChildEvent.OutputClosed)
                    outputClosed = true
                } else if (outputClosed && pidfd < 0) {
                    // Without a pidfd nothing can be polled for the exit, but with the output closed a blocking wait
                    // holds nothing back.
                    awaitExit()
                } else {
                    awaitReady()
                }
            }
            events.takeStdinFailure()?.let { fail(it) }
            events.awaitLetGo()
            release()
        } catch (bug: Throwable) {
            try {
                events.crashed(bug)
            } finally {
                // Nothing reads the pipes from here on: a child that writes gets SIGPIPE instead of blocking forever.
                pipes.forEach { calls.close(it.takeFd()) }
                releaseAfter(bug)
            }
        }
    }

    /** [release] after [bug]; when that throws too, the throw is reported and the child reaped all the same. */
    private fun releaseAfter(bug: Throwable) {
        try {
            release()
        } catch (again: Throwable) {
            try {
                events.crashedAgain(bug, again)
            } finally {
                if (!exited || held) {
                    reapWhenEnded(pid, events, calls, probed = false)
                    exited = true
                    held = false
                }
            }
        }
    }

    private fun awaitReady() {
        val open = pipes.filter { it.isOpen }
        val watchesPidfd = !exited && pidfd >= 0
        val fds = (open.map { it.fd } + listOfNotNull(pidfd.takeIf { watchesPidfd }) + wake).toIntArray()
        val ready = BooleanArray(fds.size)

        val failure = calls.poll(fds, ready)
        if (failure != 0) {
            if (Errno.fromLinuxOrNull(failure) != Errno.EINTR) giveUp(failure)
            return
        }
        if (ready[fds.lastIndex]) {
            calls.takeWake(wake)
            events.takeStdinFailure()?.let {
                readPending()
                fail(it)
            }
        }
        // The exit first: awaitExit reads what the pipes hold at that moment anyway, all of it before Exited.
        if (watchesPidfd && ready[open.size]) {
            awaitExit()
            return
        }
        for ((val index, val pipe = value) in open.withIndex()) {
            if (ready[index]) {
                val _ = readOnce(pipe)
            }
        }
    }

    /**
     * Waits for the exit without reaping the child, then posts what the pipes hold at that moment, then the exit. Only
     * that much: a background job that keeps writing must not hold the exit back.
     */
    private fun awaitExit() {
        val waited = waitFor(keep = true)
        exited = true
        held = waited is Waited.Ended
        readPending()
        when (waited) {
            is Waited.Failed -> fail(ExecError.WaitFailed(pid, SystemCause.ofErrno(waited.errno), waited.errno))
            is Waited.Ended -> events.post(ChildEvent.Exited(waited.exitCode))
        }
    }

    /** Waits for the child to end, by pidfd when there is one, and reaps it unless [keep]. */
    private fun waitFor(keep: Boolean): Waited {
        events.reached(ChildStep.Wait)
        return calls.awaitChild(pidfd, pid, keep)
    }

    /** Reads and posts up to [limit] bytes of [pipe], at most a buffer's worth. Returns how many; 0 for none. */
    private fun readOnce(pipe: OutputPipe, limit: Int = READ_SIZE): Int {
        events.reached(ChildStep.Read)
        while (true) {
            val read = calls.read(pipe.fd, buffer, minOf(limit, READ_SIZE))
            if (!read.failed) {
                if (read.value == 0) {
                    closePipe(pipe)
                } else {
                    post(pipe.decoder.feed(buffer, read.value), pipe.stream)
                }
                return read.value
            }
            when (readFailureOf(read.errno)) {
                ReadFailure.Interrupted -> continue
                ReadFailure.NothingYet -> {}
                ReadFailure.Failed -> {
                    fail(ExecError.ReadFailed(pipe.stream, SystemCause.ofErrno(read.errno), read.errno))
                    closePipe(pipe)
                }
            }
            return 0
        }
    }

    /** Reads what each open pipe holds at this moment, and no more. */
    private fun readPending() {
        for (pipe in pipes) {
            var unread = if (pipe.isOpen) calls.pending(pipe.fd) else 0
            while (unread > 0) {
                val read = readOnce(pipe, unread)
                if (read == 0) break
                unread -= read
            }
        }
    }

    /** Posts [error] after what the decoders still hold: nothing is posted after a [ChildEvent.Failed]. */
    private fun fail(error: ExecError) {
        for (pipe in pipes) {
            if (pipe.isOpen) post(pipe.decoder.end(), pipe.stream)
        }
        events.post(ChildEvent.Failed(error))
    }

    private fun closePipe(pipe: OutputPipe) {
        post(pipe.decoder.end(), pipe.stream)
        calls.close(pipe.takeFd())
    }

    private fun post(text: String, stream: ChildStream) {
        if (text.isNotEmpty()) events.post(ChildEvent.Output(text, stream))
    }

    /** After a poll failed with [errno]: report it after what the pipes hold, let go of them, still reap the child. */
    private fun giveUp(errno: Int) {
        readPending()
        fail(ExecError.WaitFailed(pid, SystemCause.ofErrno(errno), errno))
        pipes.filter { it.isOpen }.forEach { closePipe(it) }
        if (!exited) awaitExit()
        outputClosed = true
    }

    /**
     * Stops `stop` from signalling, then reaps the child, which frees its pid for reuse. After a throw it first waits
     * for the child to end, unless that was done; called again, it reaps nothing twice.
     */
    private fun release() {
        try {
            if (!exited) {
                held = waitFor(keep = true) is Waited.Ended
                exited = true
            }
            events.release()
            if (held) {
                // Fails only when something else in this process reaped the child first, which leaves nothing to do.
                val _ = waitFor(keep = false)
                held = false
                events.reached(ChildStep.Reaped)
            }
        } finally {
            calls.close(pidfd.also { pidfd = -1 })
        }
    }
}
