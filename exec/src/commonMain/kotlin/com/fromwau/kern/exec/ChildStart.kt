package com.fromwau.kern.exec

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmInline

/** The threads and system calls a backend starts a child with. */
internal interface ChildStarter {
    /** The calls of one start, used on the starting thread and by the child's callers under its lock. */
    fun startCalls(): ChildCalls

    /** Runs [body] on this thread with the calls that open a start's descriptors. */
    fun <T> streamCalls(body: (StreamCalls) -> T): T

    /**
     * Runs [body] on a new thread for the child of [events], reaching [ChildStep.ThreadStart] first. Returns null, or
     * why [command] fails to start as the system did not start the thread.
     */
    fun startThread(
        command: Command,
        role: String,
        events: ChildEvents,
        body: () -> Unit,
    ): ExecError.StartError?

    /** Runs [body] on the reader thread with the calls that thread owns. */
    fun <T> readerCalls(body: (ChildCalls) -> T): T

    /**
     * Writes all of [bytes] to [fd], then closes it; a throw leaves it open. Returns null when done or the child closed
     * its end, else why not.
     */
    fun writeAll(
        fd: Int,
        bytes: ByteArray,
    ): ExecError.StdinFailed?

    /** Starts [program], the path found for [name], with [environment] and the child ends of [fds]. */
    fun spawn(
        command: Command,
        name: String,
        program: String,
        environment: List<ByteArray>,
        fds: StartFds,
    ): Result<Spawned, ExecError.StartError>
}

/**
 * Starts [command] as [program], the path [lookUp] gave for [name], with [environment] as `NAME=value` entries.
 * Returns once the program runs or with the reason it does not.
 */
@OptIn(ExperimentalAtomicApi::class)
internal fun ChildStarter.start(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
): Result<Child, ExecError.StartError> {
    val calls = startCalls()
    val fds = StartFds(calls)
    val events: ChildEvents
    try {
        val stdin = command.stdin
        streamCalls { fds.open(command, it) }?.let { return fds.failed(it) }
        events = ChildEvents(fds.wake, calls, testProbe.load())
        if (stdin is Stdin.Bytes) {
            val writer = fds.stdinWriter
            val write = testStdinWrite.load()
            startThread(command, "stdin", events) { writeStdin(writer, stdin.bytes, events, write, calls) }
                ?.let { return fds.failed(it) }
            fds.stdinWriter = -1
        }
        // From here on the reader thread owns every descriptor left.
        val readChild = {
            readerCalls { owned ->
                spawnAndRead(fds, events, owned) { spawn(command, name, program, environment, fds) }
            }
        }
        startThread(command, "reader", events, readChild)?.let { return fds.failed(it) }
    } catch (bug: Throwable) {
        fds.closeAll()
        throw bug
    }
    return events.awaitStart().map { pid -> StartedChild(pid, events) }
}

/**
 * Runs on a thread of its own, so a child that writes before it reads cannot block `start`. Closes [fd] with [calls]
 * unless [writeAll][ChildStarter.writeAll] did; [write] stands in for the system when set.
 */
private fun ChildStarter.writeStdin(
    fd: Int,
    bytes: ByteArray,
    events: ChildEvents,
    write: ((ByteArray) -> ExecError.StdinFailed?)?,
    calls: ChildCalls,
) {
    var closed = false
    val failure = try {
        events.reached(ChildStep.WriteStdin)
        if (write != null) write(bytes) else writeAll(fd, bytes).also { closed = true }
    } catch (bug: Throwable) {
        // Recorded before the close below, which may let the child end.
        events.crashed(bug)
        return
    } finally {
        if (!closed) calls.close(fd)
    }
    if (failure != null) events.stdinFailed(failure)
}

/** The system calls that open a start's descriptors, each closed on exec. */
internal interface StreamCalls {
    /** A pipe into [ends], its read end first and non-blocking when [nonblockingRead]. Returns 0 or errno. */
    fun pipe(
        nonblockingRead: Boolean,
        ends: IntArray,
    ): Int

    /** `/dev/null`, opened write-only when [write], else read-only. */
    fun openDevNull(write: Boolean): Opened

    /** A copy of [fd] numbered above the standard three. */
    fun duplicate(fd: Int): Opened

    /** The file at [path] as [StreamPlan.File] opens it. */
    fun openOutputFile(
        path: String,
        append: Boolean,
    ): Opened

    /** An eventfd that does not block. */
    fun eventfd(): Opened
}

/** What opening a descriptor gave: the new [fd], or a failure with [errno]. */
@JvmInline
internal value class Opened private constructor(private val raw: Int) {
    val failed: Boolean get() = raw < 0

    val fd: Int get() = if (raw < 0) -1 else raw

    val errno: Int get() = if (raw < 0) -raw else 0

    companion object {
        fun of(fd: Int) = Opened(fd)

        fun failed(errno: Int) = Opened(-errno)
    }
}

/**
 * Opens every descriptor [command] needs with [calls], all close-on-exec, and a read end only for a piped stream.
 * Returns null or why nothing can start.
 */
internal fun StartFds.open(
    command: Command,
    calls: StreamCalls,
): ExecError.StartError? {
    val pair = IntArray(2)
    command.openStreams({ calls.carryOut(command, it, pair) }, ::keep)?.let { return it }
    val opened = calls.eventfd()
    if (opened.failed) return command.startFailed(opened.errno)
    wake = opened.fd
    return null
}

/** Opens what [plan] says, using [pair] for a pipe. */
private fun StreamCalls.carryOut(
    command: Command,
    plan: StreamPlan,
    pair: IntArray,
): Result<StreamEnds, ExecError.StartError> {
    val opened = when (plan) {
        is StreamPlan.Pipe -> {
            val failure = pipe(plan.nonblockingRead, pair)
            if (failure != 0) return Err(plan.failure(command, failure))
            return Ok(if (plan.childReads) StreamEnds(pair[0], pair[1]) else StreamEnds(pair[1], pair[0]))
        }
        is StreamPlan.DevNull -> openDevNull(plan.write)
        is StreamPlan.Dup -> duplicate(plan.fd)
        is StreamPlan.Inherited -> duplicate(plan.fd)
        is StreamPlan.File -> openOutputFile(plan.path, plan.append)
    }
    if (!opened.failed) return Ok(StreamEnds(opened.fd))
    return plan.instead(opened.errno)?.let { carryOut(command, it, pair) } ?: Err(plan.failure(command, opened.errno))
}

/** A child [ChildStarter.start] started, run by its [events]. */
private class StartedChild(override val pid: Int, private val events: ChildEvents) : Child {
    override fun next(): ChildEvent? = events.next()

    override fun stop(signal: Signal): EmptyResult<ExecError> = events.stop(pid, signal)

    override fun detach() = events.detach()
}
