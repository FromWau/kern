@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.KERN_EXEC_STEP_CHDIR
import com.fromwau.kern.exec.spawn.KERN_EXEC_STEP_EXEC
import com.fromwau.kern.exec.spawn.KERN_EXEC_WRITE_TOOK_NONE
import com.fromwau.kern.exec.spawn.kern_exec_eventfd
import com.fromwau.kern.exec.spawn.kern_exec_pipe
import com.fromwau.kern.exec.spawn.kern_exec_spawn
import com.fromwau.kern.exec.spawn.kern_exec_start_thread
import com.fromwau.kern.exec.spawn.kern_exec_write_all
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.text.encodeUtf8
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.set
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.posix.F_DUPFD_CLOEXEC
import platform.posix.O_APPEND
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_NOCTTY
import platform.posix.O_RDONLY
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.open

/**
 * Starts [command] as [program], the path [lookUp] gave for [name], with [environment] as `NAME=value` entries.
 * Returns once the program runs or with the reason it does not.
 */
internal fun startLinuxChild(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
): Result<Child, ExecError.StartError> {
    val fds = StartFds(LinuxCalls)
    val stdin = command.stdin
    fds.open(command)?.let { return fds.failed(it) }
    val events = ChildEvents(fds.wake, LinuxCalls)

    if (stdin is Stdin.Bytes) {
        val writer = fds.stdinWriter
        val write = testStdinWrite
        val started = startThread { writeStdin(writer, stdin.bytes, events, write) }
        if (started != 0) return fds.failed(command.startFailed(started))
        fds.stdinWriter = -1
    }
    val started = startThread {
        spawnAndRead(fds, events, LinuxCalls) { spawn(command, name, program, environment, fds) }
    }
    if (started != 0) return fds.failed(command.startFailed(started))
    return events.awaitStart().map { pid -> LinuxChild(pid, events) }
}

private class LinuxChild(override val pid: Int, private val events: ChildEvents) : Child {
    override fun next(): ChildEvent? = events.next()

    override fun stop(signal: Signal): EmptyResult<ExecError> = events.stop(pid, signal)

    override fun detach() = events.detach()
}

/**
 * Opens every descriptor [command] needs, all close-on-exec, and a read end only for a piped stream. Returns null or why
 * nothing can start.
 */
private fun StartFds.open(command: Command): ExecError.StartError? = memScoped {
    val pair = allocArray<IntVar>(2)
    val failed = command.openStreams({ carryOut(command, it, pair) }) { stream, ends ->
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
    if (failed != null) return failed
    wake = kern_exec_eventfd()
    if (wake < 0) return command.startFailed(errno)
    null
}

/** Opens what [plan] says, using [pair] for a pipe. */
private fun carryOut(
    command: Command,
    plan: StreamPlan,
    pair: CPointer<IntVar>,
): Result<StreamEnds, ExecError.StartError> {
    val fd = when (plan) {
        is StreamPlan.Pipe -> {
            val failure = kern_exec_pipe(pair, if (plan.nonblockingRead) 1 else 0)
            if (failure != 0) return Err(plan.failure(command, failure))
            return Ok(if (plan.childReads) StreamEnds(pair[0], pair[1]) else StreamEnds(pair[1], pair[0]))
        }
        is StreamPlan.DevNull -> open("/dev/null", (if (plan.write) O_WRONLY else O_RDONLY) or O_CLOEXEC)
        is StreamPlan.Dup -> fcntl(plan.fd, F_DUPFD_CLOEXEC, 3)
        is StreamPlan.Inherited -> fcntl(plan.fd, F_DUPFD_CLOEXEC, 3)
        is StreamPlan.File -> {
            val flags = O_WRONLY or O_CREAT or O_NOCTTY or O_CLOEXEC or if (plan.append) O_APPEND else O_TRUNC
            open(plan.path, flags, NEW_FILE_MODE)
        }
    }
    if (fd >= 0) return Ok(StreamEnds(fd))
    val failure = errno
    return plan.instead(failure)?.let { carryOut(command, it, pair) } ?: Err(plan.failure(command, failure))
}

private fun spawn(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
    fds: StartFds,
): Result<Spawned, ExecError.StartError> = memScoped {
    val error = alloc<IntVar>()
    val pidfd = alloc<IntVar>()
    val result = kern_exec_spawn(
        program,
        cStrings(command.argv.map { it.encodeUtf8() }),
        cStrings(environment),
        command.workingDirectory?.toString(),
        fds.stdinChild,
        fds.stdoutChild,
        fds.stderrChild,
        if (command.newSession) 1 else 0,
        error.ptr,
        pidfd.ptr,
    )
    if (result > 0) return Ok(Spawned(result, pidfd.value))
    val step = startStepOf(-result, directory = KERN_EXEC_STEP_CHDIR, program = KERN_EXEC_STEP_EXEC)
    Err(command.startFailure(step, error.value, name, program))
}

/** A null-terminated C array of [strings], each NUL-terminated, freed with this scope. */
private fun MemScope.cStrings(strings: List<ByteArray>): CPointer<CPointerVar<ByteVar>> {
    val array = allocArray<CPointerVar<ByteVar>>(strings.size + 1)
    strings.forEachIndexed { index, bytes ->
        val string = allocArray<ByteVar>(bytes.size + 1)
        bytes.forEachIndexed { at, byte -> string[at] = byte }
        string[bytes.size] = 0
        array[index] = string
    }
    array[strings.size] = null
    return array
}

/**
 * Writes the stdin of each child started while it is set, in place of the system, on the thread that would. A test
 * fails the write with it: it returns null when done, or the failure.
 */
internal var testStdinWrite: ((ByteArray) -> ExecError.StdinFailed?)? = null

/**
 * Runs on a thread of its own, so a child that writes before it reads cannot block `start`. Closes [fd]; [write]
 * stands in for the system when set.
 */
private fun writeStdin(
    fd: Int,
    bytes: ByteArray,
    events: ChildEvents,
    write: ((ByteArray) -> ExecError.StdinFailed?)?,
) {
    val failure = try {
        if (write != null) write(bytes) else writeAll(fd, bytes)
    } catch (bug: Throwable) {
        // Recorded before the close below, which may let the child end.
        events.crashed(bug)
        return
    } finally {
        // writeAll closed it already.
        if (write != null) close(fd)
    }
    if (failure != null) events.stdinFailed(failure)
}

/** Writes all of [bytes] to [fd], then closes it. Returns null when done or the child closed its end, else why not. */
private fun writeAll(fd: Int, bytes: ByteArray): ExecError.StdinFailed? {
    val failure = if (bytes.isEmpty()) {
        kern_exec_write_all(fd, null, 0u)
    } else {
        bytes.usePinned { kern_exec_write_all(fd, it.addressOf(0), bytes.size.convert()) }
    }
    return when (failure) {
        0 -> null
        KERN_EXEC_WRITE_TOOK_NONE -> WROTE_NONE
        else -> ExecError.StdinFailed(SystemCause.ofErrno(failure), failure)
    }
}

/** Runs [body] on a new detached thread. Returns 0 or the error that kept the thread from starting. */
private fun startThread(body: () -> Unit): Int {
    val reference = StableRef.create(body)
    val failure = kern_exec_start_thread(staticCFunction(::runThread), reference.asCPointer())
    if (failure != 0) reference.dispose()
    return failure
}

private fun runThread(argument: COpaquePointer?): COpaquePointer? {
    val reference = argument?.asStableRef<() -> Unit>() ?: return null
    val body = reference.get()
    reference.dispose()
    body()
    return null
}
