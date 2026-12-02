package com.fromwau.kern.exec

import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.map
import com.fromwau.kern.text.Utf8Stream
import com.fromwau.kern.text.encodeUtf8
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.StructLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandle
import java.lang.invoke.VarHandle
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

// <fcntl.h>, <sys/eventfd.h>, <sys/ioctl.h>, <spawn.h>, <signal.h>, <sys/wait.h>, <poll.h>, <errno.h> and the
// syscall number of pidfd_open: the same on x86_64 and aarch64 Linux.
private const val O_RDONLY = 0
private const val O_WRONLY = 1
private const val O_CREAT = 0x40
private const val O_NOCTTY = 0x100
private const val O_TRUNC = 0x200
private const val O_APPEND = 0x400
private const val F_DUPFD_CLOEXEC = 1030
private const val O_NONBLOCK = 0x800L
private const val O_CLOEXEC = 0x80000
private const val F_SETFL = 4
private const val EFD_NONBLOCK = 0x800
private const val EFD_CLOEXEC = 0x80000
private const val FIONREAD = 0x541BL

private const val P_PID = 1
private const val P_PIDFD = 3
private const val WEXITED = 4
private const val WNOWAIT = 0x01000000
private const val CLD_EXITED = 1
private const val POLLIN: Short = 1

// glibc's sizes are 80 for the file actions, 336 for the attributes, 128 for a sigset_t and a siginfo_t; the room
// beyond costs nothing.
private const val FILE_ACTIONS_BYTES = 256L
private const val AF_UNIX = 1
private const val SOCK_SEQPACKET = 5
private const val SOCK_CLOEXEC = 0x80000
private const val MSG_CMSG_CLOEXEC = 0x40000000
private const val SOL_SOCKET = 1
private const val SCM_RIGHTS = 1

// x86_64's struct msghdr, iovec and the cmsghdr holding one descriptor.
private const val MSGHDR_BYTES = 56L
private const val MSGHDR_IOV = 16L
private const val MSGHDR_IOVLEN = 24L
private const val MSGHDR_CONTROL = 32L
private const val MSGHDR_CONTROLLEN = 40L
private const val IOVEC_BYTES = 16L
private const val CMSG_SPACE_INT = 24L
private const val CMSG_LEN_INT = 20L
private const val CMSG_LEVEL = 8L
private const val CMSG_TYPE = 12L
private const val CMSG_DATA = 16L

// Where the helper finds its socket, how big a message of the start may be, and how it reports a failed step.
private const val HELPER_SOCKET = 3
private const val HELPER_MESSAGE_BYTES = 65_536
private const val HELPER_REPORT_BYTES = 8L
private const val HELPER_STEP_DIRECTORY = 2
private const val HELPER_STEP_PROGRAM = 3
private const val SIGINFO_BYTES = 128L
private const val SIGINFO_CODE = 8L
private const val SIGINFO_STATUS = 24L
private const val POLLFD_BYTES = 8L

private const val READ_SIZE = 64 * 1024

/** The libc calls a child needs, each capturing errno where its failure is reported. */
private object Libc {
    private val linker = Linker.nativeLinker()
    private val errnoState = Linker.Option.captureCallState("errno")
    val stateLayout: StructLayout = Linker.Option.captureStateLayout()
    private val errnoHandle: VarHandle = stateLayout.varHandle(MemoryLayout.PathElement.groupElement("errno"))

    fun errno(state: MemorySegment): Int = errnoHandle.get(state, 0L) as Int

    /** libc's `char **environ`. */
    val environ: MemorySegment = linker.defaultLookup().find("environ").orElseThrow().reinterpret(ADDRESS.byteSize())

    private fun handle(name: String, descriptor: FunctionDescriptor, vararg options: Linker.Option): MethodHandle =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

    private fun optional(name: String, descriptor: FunctionDescriptor): MethodHandle? =
        linker.defaultLookup().find(name).map { linker.downcallHandle(it, descriptor) }.orElse(null)

    private fun variadicFrom(index: Int) = Linker.Option.firstVariadicArg(index)

    val pipe2 = handle("pipe2", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), errnoState)
    val open = handle(
        "open",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        variadicFrom(2),
    )
    val fcntl = handle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_LONG),
        errnoState,
        variadicFrom(2),
    )
    val eventfd = handle("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    val close = handle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    val read = handle("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), errnoState)
    val write = handle("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), errnoState)
    val poll = handle("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT), errnoState)
    val ioctl = handle(
        "ioctl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS),
        errnoState,
        variadicFrom(2),
    )
    val waitid = handle("waitid", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT), errnoState)
    val kill = handle("kill", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    val socketpair = handle(
        "socketpair",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    val recvmsg = handle("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT), errnoState)
    val strerror = handle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))

    val posixSpawn = handle(
        "posix_spawn",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    )

    val fileActionsInit = handle("posix_spawn_file_actions_init", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    val fileActionsDestroy = handle("posix_spawn_file_actions_destroy", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    val addDup2 = handle(
        "posix_spawn_file_actions_adddup2",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
    )

    // glibc 2.29 and 2.34 on: without the first a working folder cannot be set, without the second an inherited
    val addCloseFrom = optional(
        "posix_spawn_file_actions_addclosefrom_np",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
    )

}

/** Loads every libc call, which throws when the JDK refuses this library native access. */
internal fun loadLibc() {
    val _ = Libc.close
}

/** This process's `NAME=value` entries as the bytes libc holds them, read from `environ` in its order. */
internal fun inheritedEnvironment(): List<ByteArray> {
    val entries = Libc.environ.get(ADDRESS, 0).reinterpret(Long.MAX_VALUE)
    val found = mutableListOf<ByteArray>()
    var index = 0L
    while (true) {
        val entry = entries.getAtIndex(ADDRESS, index++)
        if (entry == MemorySegment.NULL) return found
        val text = entry.reinterpret(Long.MAX_VALUE)
        var length = 0L
        while (text.get(JAVA_BYTE, length) != 0.toByte()) length++
        found += text.asSlice(0, length).toArray(JAVA_BYTE)
    }
}

/** The points in a child's life where [testProbe] is called. */
internal enum class FfmStep {
    ThreadStart,
    Spawn,
    Started,
    Read,
    WriteStdin,
    Wait,
    Reaped,
    Stop,
    Wake,
}

/** Called at each [FfmStep] of the children started while it is set: a test throws from it as a bug in kern would. */
internal val testProbe = AtomicReference<((FfmStep) -> Unit)?>(null)

/**
 * Writes the stdin of each child started while it is set, in place of the system, on the thread that would. A test
 * fails the write with it: it returns null when done, or the failure's message.
 */
internal val testStdinWrite = AtomicReference<((ByteArray) -> String?)?>(null)

/** Starts [command] as [program], the path [lookUp] gave, with [environment] as `NAME=value` entries. */
internal fun startFfmChild(
    command: Command,
    program: String,
    environment: List<ByteArray>,
): Result<Child, ExecError.StartError> {
    val fds = StartFds()
    val events: FfmEvents
    try {
        val stdin = command.stdin
        fds.open(command)?.let { return fds.failed(it) }
        events = FfmEvents(fds.wake, testProbe.get())
        if (stdin is Stdin.Bytes) {
            val writer = fds.stdinWriter
            val write = testStdinWrite.get()
            daemon("stdin", events) { writeStdin(writer, stdin.bytes, events, write) }
                ?.let { return fds.failed(ExecError.StartFailed(command.argv, it)) }
            fds.stdinWriter = -1
        }
        // From here on the reader thread owns every descriptor left.
        daemon("reader", events) { spawnAndRead(command, program, environment, fds, events) }
            ?.let { return fds.failed(ExecError.StartFailed(command.argv, it)) }
    } catch (bug: Throwable) {
        fds.closeAll()
        throw bug
    }
    return events.awaitStart().map { pid -> FfmChild(pid, events) }
}

private class FfmChild(override val pid: Int, private val events: FfmEvents) : Child {
    override fun next(): ChildEvent? = events.next()

    override fun stop(signal: Signal): EmptyResult<ExecError> = events.stop(pid, signal)

    override fun detach() = events.detach()
}

/**
 * Runs [body] on a new daemon thread, so a child still running never keeps this process from exiting. Returns null, or
 * why the system started no thread.
 */
private fun daemon(role: String, events: FfmEvents, body: () -> Unit): String? {
    val thread = Thread(body, "kern-exec-$role").apply { isDaemon = true }
    return try {
        events.reached(FfmStep.ThreadStart)
        thread.start()
        null
    } catch (refused: OutOfMemoryError) {
        // How the JVM reports the errno of pthread_create: the system's thread limit, or no memory for a stack.
        refused.message ?: refused.toString()
    }
}

/** The descriptors a start opens; each is -1 once closed or handed to the thread that owns it. */
private class StartFds {
    var stdinChild = -1
    var stdinWriter = -1
    var stdoutRead = -1
    var stdoutChild = -1
    var stderrRead = -1
    var stderrChild = -1
    var wake = -1

    /**
     * Opens every descriptor [command] needs, all close-on-exec, and a read end only for a piped stream. Returns null
     * or why nothing can start.
     */
    fun open(command: Command): ExecError.StartError? = Arena.ofConfined().use { arena ->
        val state = arena.allocate(Libc.stateLayout)
        val pair = arena.allocate(JAVA_INT, 2)
        if (command.stdin is Stdin.Bytes) {
            val failure = pipe(state, pair, nonblockingRead = false)
            if (failure != 0) return ExecError.StartFailed(command.argv, reason(failure))
            stdinChild = pair.getAtIndex(JAVA_INT, 0)
            stdinWriter = pair.getAtIndex(JAVA_INT, 1)
        } else {
            stdinChild = Libc.open.invokeWithArguments(state, arena.allocateFrom("/dev/null"), O_RDONLY or O_CLOEXEC, 0)
                as Int
            if (stdinChild < 0) return ExecError.StartFailed(command.argv, reason(Libc.errno(state)))
        }
        stdoutChild = when (val opened = openOutput(arena, state, pair, command, ChildStream.Stdout, command.stdout)) {
            is Ok -> opened.value
            is Err -> return opened.error
        }
        stderrChild = when (val opened = openOutput(arena, state, pair, command, ChildStream.Stderr, command.stderr)) {
            is Ok -> opened.value
            is Err -> return opened.error
        }
        wake = Libc.eventfd.invokeWithArguments(state, 0, EFD_CLOEXEC or EFD_NONBLOCK) as Int
        if (wake < 0) return ExecError.StartFailed(command.argv, reason(Libc.errno(state)))
        null
    }

    /**
     * The child's end of [stream], opened as [output] says; a pipe's read end goes into [stdoutRead] or [stderrRead].
     */
    private fun openOutput(
        arena: Arena,
        state: MemorySegment,
        pair: MemorySegment,
        command: Command,
        stream: ChildStream,
        output: Output,
    ): Result<Int, ExecError.StartError> {
        val fd = when (output) {
            Output.Pipe -> {
                val failure = pipe(state, pair, nonblockingRead = true)
                if (failure != 0) return Err(ExecError.StartFailed(command.argv, reason(failure)))
                if (stream == ChildStream.Stdout) {
                    stdoutRead = pair.getAtIndex(JAVA_INT, 0)
                } else {
                    stderrRead = pair.getAtIndex(JAVA_INT, 0)
                }
                pair.getAtIndex(JAVA_INT, 1)
            }
            Output.Discard ->
                Libc.open.invokeWithArguments(state, arena.allocateFrom("/dev/null"), O_WRONLY or O_CLOEXEC, 0) as Int
            Output.Inherit -> duplicate(state, if (stream == ChildStream.Stdout) 1 else 2)
            Output.ToStdout -> duplicate(state, stdoutChild)
            is Output.File -> {
                val flags = O_WRONLY or O_CREAT or O_NOCTTY or O_CLOEXEC or if (output.append) O_APPEND else O_TRUNC
                val path = cString(arena, command.fileOf(output))
                val opened = Libc.open.invokeWithArguments(state, path, flags, NEW_FILE_MODE) as Int
                if (opened < 0) {
                    return Err(ExecError.OutputFileFailed(output.path, stream, reason(Libc.errno(state))))
                }
                opened
            }
        }
        return if (fd < 0) Err(ExecError.StartFailed(command.argv, reason(Libc.errno(state)))) else Ok(fd)
    }

    /** A close-on-exec copy of [fd] above the standard three, or -1 with errno in [state]. */
    private fun duplicate(state: MemorySegment, fd: Int): Int =
        Libc.fcntl.invokeWithArguments(state, fd, F_DUPFD_CLOEXEC, 3L) as Int

    /** A pipe into [pair] whose both ends close on exec. Returns 0 or errno. */
    private fun pipe(state: MemorySegment, pair: MemorySegment, nonblockingRead: Boolean): Int {
        if (Libc.pipe2.invokeWithArguments(state, pair, O_CLOEXEC) as Int != 0) return Libc.errno(state)
        if (nonblockingRead && Libc.fcntl.invokeWithArguments(state, pair.getAtIndex(JAVA_INT, 0), F_SETFL, O_NONBLOCK)
                as Int != 0
        ) {
            val failure = Libc.errno(state)
            closeFd(pair.getAtIndex(JAVA_INT, 0))
            closeFd(pair.getAtIndex(JAVA_INT, 1))
            return failure
        }
        return 0
    }

    fun closeChildEnds() {
        closeFd(stdinChild.also { stdinChild = -1 })
        closeFd(stdoutChild.also { stdoutChild = -1 })
        closeFd(stderrChild.also { stderrChild = -1 })
    }

    fun closeReadEnds() {
        closeFd(stdoutRead.also { stdoutRead = -1 })
        closeFd(stderrRead.also { stderrRead = -1 })
    }

    fun closeAll() {
        closeChildEnds()
        closeReadEnds()
        closeFd(stdinWriter.also { stdinWriter = -1 })
        closeFd(wake.also { wake = -1 })
    }

    fun failed(error: ExecError.StartError): Err<ExecError.StartError> {
        closeAll()
        return Err(error)
    }
}

/**
 * Runs on the reader thread: starts the child, hands the outcome to `start`, then reads the child to its end. A throw
 * is a bug in kern, [FfmEvents.crashed]; the descriptors are still closed and the child still reaped.
 */
private fun spawnAndRead(
    command: Command,
    program: String,
    environment: List<ByteArray>,
    fds: StartFds,
    events: FfmEvents,
) {
    var pid = -1
    var reader: Reader? = null
    try {
        events.reached(FfmStep.Spawn)
        val spawned = spawn(command, program, environment, fds)
        fds.closeChildEnds()
        when (spawned) {
            is Err -> {
                fds.closeReadEnds()
                events.startFailed(spawned)
            }
            is Ok -> {
                pid = spawned.value.pid
                events.started(pid)
                events.reached(FfmStep.Started)
                Arena.ofConfined().use { arena ->
                    Reader(arena, pid, spawned.value.pidfd, fds.stdoutRead, fds.stderrRead, fds.wake, events)
                        .also { reader = it }
                        .run()
                }
            }
        }
    } catch (bug: Throwable) {
        // In a finally, as a throw from the uncaught exception handler leaves the child to clean up all the same.
        try {
            events.crashed(bug)
        } finally {
            // A reader lets go of the child even when it throws.
            if (reader == null) {
                fds.closeChildEnds()
                // Nothing reads the pipes: a child that writes gets SIGPIPE instead of blocking forever.
                fds.closeReadEnds()
                if (pid >= 0) {
                    try {
                        reapWhenEnded(pid, events)
                    } catch (again: Throwable) {
                        try {
                            events.crashedAgain(bug, again)
                        } finally {
                            reapWhenEnded(pid, events, probed = false)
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
 * passes no [FfmStep], so it reaps a child after a throw at one of them.
 */
private fun reapWhenEnded(pid: Int, events: FfmEvents, probed: Boolean = true) = Arena.ofConfined().use { arena ->
    val state = arena.allocate(Libc.stateLayout)
    val siginfo = arena.allocate(SIGINFO_BYTES, 8)
    fun waitFor(options: Int): Int {
        if (probed) events.reached(FfmStep.Wait)
        while (true) {
            if (Libc.waitid.invokeWithArguments(state, P_PID, pid, siginfo, options) as Int == 0) return 0
            val errno = Libc.errno(state)
            if (errno != Errno.EINTR.number) return errno
        }
    }
    val ended = waitFor(WEXITED or WNOWAIT)
    events.release()
    if (ended == 0) {
        val _ = waitFor(WEXITED)
    }
}

/**
 * Starts [program] through kern's spawn helper with the child ends of [fds] as its stdin, stdout and stderr. The helper
 * opens its own pidfd and sends it back, then becomes [program] in a process group of its own, keeping its pid, so the
 * pidfd can never name another process.
 */
private fun spawn(
    command: Command,
    program: String,
    environment: List<ByteArray>,
    fds: StartFds,
): Result<Spawned, ExecError.StartError> {
    val helper = when (val located = spawnHelper) {
        is Ok -> located.value
        is Err -> return located
    }
    return Arena.ofConfined().use { arena ->
        val state = arena.allocate(Libc.stateLayout)
        val pair = arena.allocate(JAVA_INT, 2)
        if (Libc.socketpair.invokeWithArguments(state, AF_UNIX, SOCK_SEQPACKET or SOCK_CLOEXEC, 0, pair) as Int != 0) {
            return@use Err(ExecError.StartFailed(command.argv, reason(Libc.errno(state))))
        }
        val parentEnd = pair.getAtIndex(JAVA_INT, 0)
        val childEnd = pair.getAtIndex(JAVA_INT, 1)
        val started = startHelper(arena, helper, fds, childEnd)
        closeFd(childEnd)
        try {
            when (started) {
                is Err -> started
                is Ok -> handOver(arena, command, program, environment, started.value, parentEnd)
            }
        } finally {
            closeFd(parentEnd)
        }
    }
}

/** Starts [helper] with [fds] as its stdin, stdout and stderr and [socket] at [HELPER_SOCKET]: its pid, or why not. */
private fun startHelper(
    arena: Arena,
    helper: java.nio.file.Path,
    fds: StartFds,
    socket: Int,
): Result<Int, ExecError.StartError> {
    val actions = arena.allocate(FILE_ACTIONS_BYTES, 16)
    var failure = Libc.fileActionsInit.invokeWithArguments(actions) as Int
    if (failure != 0) return Err(ExecError.Unsupported("kern's spawn helper could not be started: ${reason(failure)}"))
    try {
        val moves = listOf(fds.stdinChild to 0, fds.stdoutChild to 1, fds.stderrChild to 2, socket to HELPER_SOCKET)
        for ((from, to) in moves) {
            failure = Libc.addDup2.invokeWithArguments(actions, from, to) as Int
            if (failure != 0) return Err(ExecError.StartFailed(listOf(helper.toString()), reason(failure)))
        }
        Libc.addCloseFrom?.let { addCloseFrom ->
            failure = addCloseFrom.invokeWithArguments(actions, HELPER_SOCKET + 1) as Int
            if (failure != 0) return Err(ExecError.StartFailed(listOf(helper.toString()), reason(failure)))
        }
        val pid = arena.allocate(JAVA_INT)
        val path = helper.toString()
        failure = Libc.posixSpawn.invokeWithArguments(
            pid,
            cString(arena, path),
            actions,
            MemorySegment.NULL,
            cStrings(arena, listOf(path, "$SPAWN_HELPER_PROTOCOL", "$HELPER_SOCKET").map { it.encodeUtf8() }),
            cStrings(arena, emptyList()),
        ) as Int
        if (failure != 0) {
            return Err(ExecError.Unsupported("kern's spawn helper at $path cannot run: ${reason(failure)}"))
        }
        return Ok(pid.get(JAVA_INT, 0))
    } finally {
        val _ = Libc.fileActionsDestroy.invokeWithArguments(actions)
    }
}

/**
 * Sends the start to the helper [pid] on [socket], then takes its pidfd and waits for it to become [program]: the
 * child with its pidfd, or why it did not start, the helper reaped.
 */
private fun handOver(
    arena: Arena,
    command: Command,
    program: String,
    environment: List<ByteArray>,
    pid: Int,
    socket: Int,
): Result<Spawned, ExecError.StartError> {
    val state = arena.allocate(Libc.stateLayout)
    val sent = send(arena, state, socket, startRequest(command, program, environment))
    val greeting = if (sent) receive(arena, state, socket) else null
    if (greeting == null) {
        val code = reapHelper(arena, pid)
        return Err(ExecError.Unsupported("kern's spawn helper refused the start and exited with $code"))
    }
    val report = receive(arena, state, socket)
    if (report == null) return Ok(Spawned(pid, greeting.fd))
    if (greeting.fd >= 0) closeFd(greeting.fd)
    val _ = reapHelper(arena, pid)
    val step = when (report.int(0)) {
        HELPER_STEP_DIRECTORY -> StartStep.WorkingDirectory
        HELPER_STEP_PROGRAM -> StartStep.Program
        else -> null
    }
    val name = command.argv.firstOrNull().orEmpty()
    return Err(command.startFailure(step, report.int(4), name, program, ::reason))
}

/** The start the helper reads: flags, the program, the working directory if any, the arguments and the environment. */
private fun startRequest(
    command: Command,
    program: String,
    environment: List<ByteArray>,
): ByteArray {
    val body = java.io.ByteArrayOutputStream()
    fun int(value: Int) = (0 until 4).forEach { body.write(value ushr (8 * it) and 0xff) }
    fun field(bytes: ByteArray) {
        int(bytes.size)
        body.write(bytes)
    }
    val directory = command.workingDirectory?.toString()
    int((if (command.newSession) SPAWN_NEW_SESSION else 0) or (if (directory != null) SPAWN_HAS_DIRECTORY else 0))
    field(program.encodeUtf8())
    directory?.let { field(it.encodeUtf8()) }
    int(command.argv.size)
    command.argv.forEach { field(it.encodeUtf8()) }
    int(environment.size)
    environment.forEach(::field)
    val size = body.size()
    return ByteArray(4) { (size ushr (8 * it) and 0xff).toByte() } + body.toByteArray()
}

/** Sends [request] on [socket] in messages the helper reads whole; false when the helper is gone. */
private fun send(
    arena: Arena,
    state: MemorySegment,
    socket: Int,
    request: ByteArray,
): Boolean {
    var at = 0
    while (at < request.size) {
        val size = minOf(HELPER_MESSAGE_BYTES, request.size - at)
        val chunk = arena.allocate(size.toLong()).copyFrom(MemorySegment.ofArray(request.copyOfRange(at, at + size)))
        val written = Libc.write.invokeWithArguments(state, socket, chunk, size.toLong()) as Long
        if (written < 0) {
            if (Libc.errno(state) == Errno.EINTR.number) continue
            return false
        }
        at += size
    }
    return true
}

/** One message the helper sent: its bytes and a descriptor it passed, or -1. */
private class HelperMessage(
    private val bytes: MemorySegment,
    val fd: Int,
) {
    fun int(at: Long): Int = bytes.get(JAVA_INT, at)
}

/** The next message on [socket], a passed descriptor made close-on-exec; null once the helper closed its end. */
private fun receive(
    arena: Arena,
    state: MemorySegment,
    socket: Int,
): HelperMessage? {
    val data = arena.allocate(HELPER_REPORT_BYTES, 8)
    val vector = arena.allocate(IOVEC_BYTES, 8)
    vector.set(ADDRESS, 0, data)
    vector.set(JAVA_LONG, 8, HELPER_REPORT_BYTES)
    val control = arena.allocate(CMSG_SPACE_INT, 8)
    val header = arena.allocate(MSGHDR_BYTES, 8)
    header.set(ADDRESS, MSGHDR_IOV, vector)
    header.set(JAVA_LONG, MSGHDR_IOVLEN, 1L)
    header.set(ADDRESS, MSGHDR_CONTROL, control)
    header.set(JAVA_LONG, MSGHDR_CONTROLLEN, CMSG_SPACE_INT)
    var received: Long
    do {
        received = Libc.recvmsg.invokeWithArguments(state, socket, header, MSG_CMSG_CLOEXEC) as Long
    } while (received < 0 && Libc.errno(state) == Errno.EINTR.number)
    if (received <= 0) return null
    val passed = header.get(JAVA_LONG, MSGHDR_CONTROLLEN) >= CMSG_LEN_INT &&
        control.get(JAVA_INT, CMSG_LEVEL) == SOL_SOCKET &&
        control.get(JAVA_INT, CMSG_TYPE) == SCM_RIGHTS
    return HelperMessage(data, if (passed) control.get(JAVA_INT, CMSG_DATA) else -1)
}

/** Waits for the helper [pid] that never became the program to end, and reaps it: its exit code, or -1. */
private fun reapHelper(
    arena: Arena,
    pid: Int,
): Int {
    val state = arena.allocate(Libc.stateLayout)
    val siginfo = arena.allocate(SIGINFO_BYTES, 8)
    while (Libc.waitid.invokeWithArguments(state, P_PID, pid, siginfo, WEXITED) as Int != 0) {
        if (Libc.errno(state) != Errno.EINTR.number) return -1
    }
    return siginfo.get(JAVA_INT, SIGINFO_STATUS)
}

/** A started child's [pid], and the [pidfd] it opened on itself before running its program, or -1 where none. */
private data class Spawned(
    val pid: Int,
    val pidfd: Int,
)

/** kern's spawn helper for this user, written once to the cache folder, or why it cannot be used. */
private val spawnHelper: Result<java.nio.file.Path, ExecError.Unsupported> by lazy {
    val cache = when (val dirs = BaseDirsFactory().create()) {
        is Ok -> dirs.value.cacheHome
        is Err -> {
            return@lazy Err(ExecError.Unsupported("the cache folder for kern's spawn helper is unknown: ${dirs.error}"))
        }
    }
    val helper = Libc::class.java.classLoader.getResourceAsStream(SPAWN_HELPER_RESOURCE)?.use { it.readBytes() }
    spawnHelperIn(Paths.get(cache.toString()), helper)
}

/** What a working directory is, as far as this process can see. */
internal enum class FolderState {
    Folder,

    /** Nothing is there, or not a folder: the native start's chdir fails with ENOENT or ENOTDIR. */
    Missing,

    /** A folder on the way cannot be searched, so this process cannot tell: the native chdir fails with EACCES. */
    Unreachable,
}

/** [path]'s [FolderState]: the JDK answers neither "exists" nor "does not exist" for a path it may not look up. */
internal fun folderState(path: String): FolderState {
    val folder = Paths.get(path)
    return when {
        Files.isDirectory(folder) -> FolderState.Folder
        Files.exists(folder) || Files.notExists(folder) -> FolderState.Missing
        else -> FolderState.Unreachable
    }
}

/** [text] as a NUL-terminated UTF-8 C string in [arena], each unpaired surrogate as U+FFFD, as native passes it. */
private fun cString(arena: Arena, text: String): MemorySegment {
    val bytes = text.encodeUtf8()
    // Zeroed, so the byte after the copy ends the string.
    return arena.allocate(bytes.size + 1L).copyFrom(MemorySegment.ofArray(bytes))
}

/** A null-terminated C array of [strings], freed with [arena]. */
private fun cStrings(arena: Arena, strings: List<ByteArray>): MemorySegment {
    val array = arena.allocate(ADDRESS, strings.size + 1L)
    strings.forEachIndexed { index, bytes ->
        // Zeroed, so the byte after the copy ends the string.
        val string = arena.allocate(bytes.size + 1L).copyFrom(MemorySegment.ofArray(bytes))
        array.setAtIndex(ADDRESS, index.toLong(), string)
    }
    array.setAtIndex(ADDRESS, strings.size.toLong(), MemorySegment.NULL)
    return array
}

/**
 * Runs on a thread of its own, so a child that writes before it reads cannot block `start`. A child that closed its
 * input gives EPIPE, which ends the write and is no error; the JVM keeps SIGPIPE from ending this process. [write]
 * stands in for the system when set.
 */
private fun writeStdin(fd: Int, bytes: ByteArray, events: FfmEvents, write: ((ByteArray) -> String?)?) {
    val failure = try {
        events.reached(FfmStep.WriteStdin)
        if (write != null) write(bytes) else Arena.ofConfined().use { arena -> writeAll(arena, fd, bytes) }
    } catch (bug: Throwable) {
        // Recorded before the close below, which may let the child end.
        events.crashed(bug)
        return
    } finally {
        closeFd(fd)
    }
    if (failure != null) events.stdinFailed(ExecError.StdinFailed(failure))
}

/** Writes all of [bytes] to [fd]. Returns null when done or the child closed its end, else the error's message. */
private fun writeAll(arena: Arena, fd: Int, bytes: ByteArray): String? {
    val state = arena.allocate(Libc.stateLayout)
    val buffer = arena.allocate(minOf(bytes.size, READ_SIZE).coerceAtLeast(1).toLong())
    var written = 0
    while (written < bytes.size) {
        val size = minOf(bytes.size - written, READ_SIZE)
        MemorySegment.copy(bytes, written, buffer, JAVA_BYTE, 0L, size)
        var offset = 0
        while (offset < size) {
            val unwritten = buffer.asSlice(offset.toLong())
            val count = Libc.write.invokeWithArguments(state, fd, unwritten, (size - offset).toLong()) as Long
            if (count > 0) {
                offset += count.toInt()
                continue
            }
            if (count == 0L) return WROTE_NONE
            val errno = Libc.errno(state)
            when (Errno.fromOrNull(errno)) {
                Errno.EINTR -> continue
                Errno.EPIPE -> return null
                else -> return reason(errno)
            }
        }
        written += size
    }
    return null
}

/** One of the child's output pipes, read non-blocking; its fd is -1 once it reached end of file. */
private class OutputPipe(var fd: Int, val stream: ChildStream) {
    val decoder = Utf8Stream()
    val isOpen: Boolean get() = fd >= 0

    fun close() = closeFd(fd.also { fd = -1 })
}

/**
 * Reads the child's output and waits for its exit in one `poll` loop, so whatever the child wrote before it ended
 * is read and posted before [ChildEvent.Exited]. The exited child is reaped only once its output closed and its
 * events were read past the end, or it was detached: until then its pid, which is its process group's id, cannot be
 * reused, so `stop` reaches the whole group and never someone else's.
 * Owns and closes every descriptor it is given.
 */
private class Reader(
    arena: Arena,
    private val pid: Int,
    private val spawnedPidfd: Int,
    stdout: Int,
    stderr: Int,
    private val wake: Int,
    private val events: FfmEvents,
) {
    private val pipes = listOf(OutputPipe(stdout, ChildStream.Stdout), OutputPipe(stderr, ChildStream.Stderr))
    private val state = arena.allocate(Libc.stateLayout)
    private val nativeBuffer = arena.allocate(READ_SIZE.toLong())
    private val buffer = ByteArray(READ_SIZE)
    private val watched = arena.allocate(POLLFD_BYTES * 4, 8)
    private val siginfo = arena.allocate(SIGINFO_BYTES, 8)
    private val count = arena.allocate(JAVA_INT)
    private val wakeValue = arena.allocate(JAVA_LONG)
    private var pidfd = -1
    private var exited = false
    private var held = false
    private var outputClosed = false

    /**
     * Reads to the end, then lets go of the child. A throw is a bug in kern, [FfmEvents.crashed]; the descriptors are
     * still closed and the child still reaped, a throw while letting go of it reported too.
     */
    fun run() {
        try {
            pidfd = spawnedPidfd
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
                pipes.forEach { it.close() }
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
                    reapWhenEnded(pid, events, probed = false)
                    exited = true
                    held = false
                }
            }
        }
    }

    private fun awaitReady() {
        val open = pipes.filter { it.isOpen }
        val watchesPidfd = !exited && pidfd >= 0
        val fds = open.map { it.fd } + listOfNotNull(pidfd.takeIf { watchesPidfd }) + wake
        fds.forEachIndexed { index, fd ->
            val offset = index * POLLFD_BYTES
            watched.set(JAVA_INT, offset, fd)
            watched.set(JAVA_SHORT, offset + 4, POLLIN)
            watched.set(JAVA_SHORT, offset + 6, 0.toShort())
        }

        if ((Libc.poll.invokeWithArguments(state, watched, fds.size.toLong(), -1) as Int) < 0) {
            val errno = Libc.errno(state)
            if (errno != Errno.EINTR.number) giveUp(reason(errno))
            return
        }
        if (ready(fds.lastIndex)) {
            val _ = Libc.read.invokeWithArguments(state, wake, wakeValue, 8L)
            events.takeStdinFailure()?.let {
                readPending()
                fail(it)
            }
        }
        // The exit first: awaitExit reads what the pipes hold at that moment anyway, all of it before Exited.
        if (watchesPidfd && ready(open.size)) {
            awaitExit()
            return
        }
        for ((index, pipe) in open.withIndex()) {
            if (ready(index)) {
                val _ = readOnce(pipe)
            }
        }
    }

    private fun ready(index: Int): Boolean = watched.get(JAVA_SHORT, index * POLLFD_BYTES + 6).toInt() != 0

    /**
     * Waits for the exit without reaping the child, then posts what the pipes hold at that moment, then the exit. Only
     * that much: a background job that keeps writing must not hold the exit back.
     */
    private fun awaitExit() {
        val failure = waitFor(keep = true)
        exited = true
        held = failure == 0
        readPending()
        if (!held) {
            fail(ExecError.WaitFailed(pid, reason(failure)))
            return
        }
        val exitedNormally = siginfo.get(JAVA_INT, SIGINFO_CODE) == CLD_EXITED
        val status = siginfo.get(JAVA_INT, SIGINFO_STATUS)
        val code = exitCodeOf(status.takeIf { exitedNormally }, status.takeUnless { exitedNormally })
        events.post(ChildEvent.Exited(code))
    }

    /** Waits for the child to end, by pidfd when there is one, and reaps it unless [keep]. Returns 0 or errno. */
    private fun waitFor(keep: Boolean): Int {
        events.reached(FfmStep.Wait)
        val options = if (keep) WEXITED or WNOWAIT else WEXITED
        var byPidfd = pidfd >= 0
        while (true) {
            val (type, id) = if (byPidfd) P_PIDFD to pidfd else P_PID to pid
            if (Libc.waitid.invokeWithArguments(state, type, id, siginfo, options) as Int == 0) return 0
            val errno = Libc.errno(state)
            when {
                // Linux 5.3 opens pidfds but can wait on one only from 5.4 on.
                byPidfd && errno == Errno.EINVAL.number -> byPidfd = false
                errno != Errno.EINTR.number -> return errno
            }
        }
    }

    /** The bytes waiting in [fd], or -1. */
    private fun pending(fd: Int): Int =
        if (Libc.ioctl.invokeWithArguments(state, fd, FIONREAD, count) as Int == 0) count.get(JAVA_INT, 0) else -1

    /** Reads and posts up to [limit] bytes of [pipe], at most a buffer's worth. Returns how many; 0 for none. */
    private fun readOnce(pipe: OutputPipe, limit: Int = READ_SIZE): Int {
        events.reached(FfmStep.Read)
        val size = minOf(limit, READ_SIZE).toLong()
        while (true) {
            val read = (Libc.read.invokeWithArguments(state, pipe.fd, nativeBuffer, size) as Long).toInt()
            if (read > 0) {
                MemorySegment.copy(nativeBuffer, JAVA_BYTE, 0L, buffer, 0, read)
                post(pipe.decoder.feed(buffer, read), pipe.stream)
                return read
            }
            if (read == 0) {
                closePipe(pipe)
                return 0
            }
            val errno = Libc.errno(state)
            when (readFailureOf(errno)) {
                ReadFailure.Interrupted -> continue
                ReadFailure.NothingYet -> {}
                ReadFailure.Failed -> {
                    fail(ExecError.ReadFailed(pipe.stream, reason(errno)))
                    closePipe(pipe)
                }
            }
            return 0
        }
    }

    /** Reads what each open pipe holds at this moment, and no more. */
    private fun readPending() {
        for (pipe in pipes) {
            var unread = if (pipe.isOpen) pending(pipe.fd) else 0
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
        pipe.close()
    }

    private fun post(text: String, stream: ChildStream) {
        if (text.isNotEmpty()) events.post(ChildEvent.Output(text, stream))
    }

    /** After a failed poll: report it after what the pipes hold, let go of them, and still reap the child. */
    private fun giveUp(reason: String) {
        readPending()
        fail(ExecError.WaitFailed(pid, reason))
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
                held = waitFor(keep = true) == 0
                exited = true
            }
            events.release()
            if (held) {
                // Fails only when something else in this process reaped the child first, which leaves nothing to do.
                val _ = waitFor(keep = false)
                held = false
                events.reached(FfmStep.Reaped)
            }
        } finally {
            closeFd(pidfd.also { pidfd = -1 })
        }
    }
}

/**
 * The events the reader thread posts and [next] takes, behind one lock. Also hands the outcome of the start to the
 * thread waiting in `start`, and sends [stop]'s signals under the same lock, so none is sent after the reader let go
 * of the child with [release]. A [ChildEvent.Failed] is the last event: the child is then read and dropped, and let go
 * of as after [ChildEvent.Exited]. A throw on the reader or stdin thread is a bug in kern, which [crashed] reports.
 */
private class FfmEvents(private val wake: Int, private val probe: ((FfmStep) -> Unit)?) {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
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
     * Hands [bug], a throw on the reader or stdin thread, to this thread's uncaught exception handler at once. The
     * first is also recorded, for [awaitStart] and [next] to rethrow unchanged, and nothing is queued from then on.
     */
    fun crashed(bug: Throwable) {
        locked { if (crash == null) crash = bug }
        report(bug)
    }

    /** Reports [again], thrown while cleaning up after [bug], and adds it to [bug] as suppressed for a later caller. */
    fun crashedAgain(bug: Throwable, again: Throwable) {
        bug.addSuppressed(again)
        if (again !== bug) report(again)
    }

    private fun report(bug: Throwable) {
        val thread = Thread.currentThread()
        thread.uncaughtExceptionHandler.uncaughtException(thread, bug)
    }

    /**
     * The outcome of the start, or the throw [crashed] recorded when the reader ended without one. A started child's
     * throw is left to [next], so the caller can still stop the child.
     */
    fun awaitStart(): Result<Int, ExecError.StartError> = locked {
        while (start == null && !ended) changed.awaitUninterruptibly()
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
            changed.awaitUninterruptibly()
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
        changed.signalAll()
        while (!exhausted && !detached && crash == null) changed.awaitUninterruptibly()
    }

    /**
     * Sends [signal] to the process group [pid] leads. Sends nothing once the child was [release]d: its pid may then
     * lead another process's group.
     */
    fun stop(pid: Int, signal: Signal): EmptyResult<ExecError> = locked {
        if (released) return@locked Ok(Unit)
        reached(FfmStep.Stop)
        Arena.ofConfined().use { arena ->
            val state = arena.allocate(Libc.stateLayout)
            val errno = if (Libc.kill.invokeWithArguments(state, -pid, signal.number) as Int == 0) {
                0
            } else {
                Libc.errno(state)
            }
            stopResult(pid, errno, ::reason)
        }
    }

    fun reached(step: FfmStep) {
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
        reached(FfmStep.Wake)
        Arena.ofConfined().use { arena ->
            val one = arena.allocate(JAVA_LONG)
            one.set(JAVA_LONG, 0, 1L)
            val _ = Libc.write.invokeWithArguments(arena.allocate(Libc.stateLayout), wake, one, 8L)
        }
    }

    private fun endLocked() {
        if (ended) return
        ended = true
        closeFd(wake)
    }

    /** Runs [block] under the lock, then wakes every waiter, since most callers change what they wait for. */
    private inline fun <T> locked(block: () -> T): T = lock.withLock {
        try {
            block()
        } finally {
            changed.signalAll()
        }
    }
}

private fun closeFd(fd: Int) {
    if (fd >= 0) {
        val _ = Libc.close.invokeWithArguments(fd)
    }
}

private fun reason(errno: Int): String {
    val message = Libc.strerror.invokeWithArguments(errno) as MemorySegment
    return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
}
