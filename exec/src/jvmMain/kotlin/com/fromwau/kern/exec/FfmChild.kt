package com.fromwau.kern.exec

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.ffm.AF_UNIX
import com.fromwau.kern.ffm.DescriptorFlag
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.MessageFlag
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.SocketMessage
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.map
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
import java.lang.invoke.MethodHandle
import java.lang.invoke.VarHandle
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicReference

// <sys/socket.h> on x86_64 Linux.
private const val SOCK_SEQPACKET = 5
private const val SOL_SOCKET = 1
private const val SCM_RIGHTS = 1

// glibc's size is 80; the room beyond costs nothing.
private const val FILE_ACTIONS_BYTES = 256L

/** The libc calls a child needs, each capturing errno where its failure is reported. */
internal object Libc {
    private val linker = Linker.nativeLinker()
    private val errnoState = Linker.Option.captureCallState("errno")
    val stateLayout: StructLayout = Linker.Option.captureStateLayout()
    private val errnoHandle: VarHandle = stateLayout.varHandle(MemoryLayout.PathElement.groupElement("errno"))

    fun errno(state: MemorySegment): Int = errnoHandle.get(state, 0L) as Int

    /** libc's `char **environ`. */
    val environ: MemorySegment = linker.defaultLookup().find("environ").orElseThrow().reinterpret(ADDRESS.byteSize())

    private fun handle(name: String, descriptor: FunctionDescriptor, vararg options: Linker.Option): MethodHandle =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

    private fun optional(name: String, descriptor: FunctionDescriptor, vararg options: Linker.Option): MethodHandle? =
        linker.defaultLookup().find(name).map { linker.downcallHandle(it, descriptor, *options) }.orElse(null)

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

    /** A copy of [fd] closed on exec, numbered [lowest] or the lowest free number above it, or -1. */
    fun duplicate(
        state: MemorySegment,
        fd: Int,
        lowest: Long,
    ): Int = fcntl.invokeWithArguments(state, fd, FcntlCommand.DUPFD_CLOEXEC.code, lowest) as Int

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
    val faccessat = handle(
        "faccessat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
    )
    val socketpair = handle(
        "socketpair",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    val recvmsg = handle("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT), errnoState)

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

    // glibc 2.27 on.
    val memfdCreate = optional("memfd_create", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), errnoState)

    // glibc 2.34 on: without it a descriptor not close-on-exec stays open in the helper until it runs the program.
    val addCloseFrom = optional(
        "posix_spawn_file_actions_addclosefrom_np",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
    )
}

/** Loads every libc call, which throws when the JDK refuses this library native access. */
internal fun loadLibc() {
    val _ = Libc.close
}

/** This process's `environ` entries as the bytes libc holds them, in their order. */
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

/** Called at each [ChildStep] of the children started while it is set: a test throws from it as a bug in kern would. */
internal val testProbe = AtomicReference<((ChildStep) -> Unit)?>(null)

/**
 * Writes the stdin of each child started while it is set, in place of the system, on the thread that would. A test
 * fails the write with it: it returns null when done, or the failure.
 */
internal val testStdinWrite = AtomicReference<((ByteArray) -> ExecError.StdinFailed?)?>(null)

/**
 * What a test changes about the spawn helpers started while it is set, each null field kept as kern has it: the
 * [protocol] version asked for, the helper's [path], the [cache] it is kept in, the [cacheFolder] it falls back to and
 * whether a [memfd] may hold it, and the [messageBytes] the start is sent in.
 */
internal data class HelperOverrides(
    val protocol: Int? = null,
    val path: Path? = null,
    val cache: SpawnHelperCache? = null,
    val cacheFolder: Path? = null,
    val memfd: Boolean = true,
    val messageBytes: Int? = null,
)

internal val testHelper = AtomicReference<HelperOverrides?>(null)

/** Starts [command] as [program], the path [lookUp] gave for [name], with [environment] as `NAME=value` entries. */
internal fun startFfmChild(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
): Result<Child, ExecError.StartError> {
    val calls = FfmCalls(Arena.ofAuto())
    val fds = StartFds(calls)
    val events: ChildEvents
    try {
        val stdin = command.stdin
        fds.open(command)?.let { return fds.failed(it) }
        events = ChildEvents(fds.wake, calls, testProbe.get())
        if (stdin is Stdin.Bytes) {
            val writer = fds.stdinWriter
            val write = testStdinWrite.get()
            if (!daemon("stdin", events) { writeStdin(writer, stdin.bytes, events, write) }) {
                return fds.failed(command.threadRefused())
            }
            fds.stdinWriter = -1
        }
        // From here on the reader thread owns every descriptor left.
        val readChild = {
            Arena.ofConfined().use { arena ->
                spawnAndRead(fds, events, FfmCalls(arena)) { spawn(command, name, program, environment, fds) }
            }
        }
        if (!daemon("reader", events, readChild)) return fds.failed(command.threadRefused())
    } catch (bug: Throwable) {
        fds.closeAll()
        throw bug
    }
    return events.awaitStart().map { pid -> FfmChild(pid, events) }
}

private class FfmChild(override val pid: Int, private val events: ChildEvents) : Child {
    override fun next(): ChildEvent? = events.next()

    override fun stop(signal: Signal): EmptyResult<ExecError> = events.stop(pid, signal)

    override fun detach() = events.detach()
}

/**
 * Runs [body] on a new daemon thread, so a child still running never keeps this process from exiting. Returns whether
 * the system started it.
 */
private fun daemon(role: String, events: ChildEvents, body: () -> Unit): Boolean {
    val thread = Thread(body, "kern-exec-$role").apply { isDaemon = true }
    return try {
        events.reached(ChildStep.ThreadStart)
        thread.start()
        true
    } catch (_: OutOfMemoryError) {
        // How the JVM reports any refusal of pthread_create, a thread limit or no memory for a stack, with no errno.
        false
    }
}

/** The start failed as the JVM could not start a thread for it. */
private fun Command.threadRefused(): ExecError.StartFailed =
    ExecError.StartFailed(argv, SystemCause.NoResources, errno = null)

/**
 * Opens every descriptor [command] needs, all close-on-exec, and a read end only for a piped stream. Returns null or why
 * nothing can start.
 */
private fun StartFds.open(command: Command): ExecError.StartError? = Arena.ofConfined().use { arena ->
    val state = arena.allocate(Libc.stateLayout)
    val pair = arena.allocate(JAVA_INT, 2)
    val failed = command.openStreams({ carryOut(arena, state, pair, command, it) }) { stream, ends ->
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
    val wakeFlags = DescriptorFlag.CLOEXEC.bit or DescriptorFlag.NONBLOCK.bit
    wake = Libc.eventfd.invokeWithArguments(state, 0, wakeFlags) as Int
    if (wake < 0) return command.startFailed(Libc.errno(state))
    null
}

/** Opens what [plan] says, using [pair] for a pipe. */
private fun carryOut(
    arena: Arena,
    state: MemorySegment,
    pair: MemorySegment,
    command: Command,
    plan: StreamPlan,
): Result<StreamEnds, ExecError.StartError> {
    val fd = when (plan) {
        is StreamPlan.Pipe -> {
            val failure = pipe(state, pair, plan.nonblockingRead)
            if (failure != 0) return Err(plan.failure(command, failure))
            val read = pair.getAtIndex(JAVA_INT, 0)
            val write = pair.getAtIndex(JAVA_INT, 1)
            return Ok(if (plan.childReads) StreamEnds(read, write) else StreamEnds(write, read))
        }
        is StreamPlan.DevNull -> {
            val flags = (if (plan.write) OpenFlag.WRONLY else OpenFlag.RDONLY).bit or OpenFlag.CLOEXEC.bit
            Libc.open.invokeWithArguments(state, arena.allocateFrom("/dev/null"), flags, 0) as Int
        }
        is StreamPlan.Dup -> Libc.duplicate(state, plan.fd, 3L)
        is StreamPlan.Inherited -> Libc.duplicate(state, plan.fd, 3L)
        is StreamPlan.File -> {
            val created = OpenFlag.WRONLY.bit or OpenFlag.CREAT.bit or OpenFlag.NOCTTY.bit or OpenFlag.CLOEXEC.bit
            val flags = created or (if (plan.append) OpenFlag.APPEND else OpenFlag.TRUNC).bit
            Libc.open.invokeWithArguments(state, cString(arena, plan.path), flags, NEW_FILE_MODE) as Int
        }
    }
    if (fd >= 0) return Ok(StreamEnds(fd))
    val failure = Libc.errno(state)
    return plan.instead(failure)?.let { carryOut(arena, state, pair, command, it) }
        ?: Err(plan.failure(command, failure))
}

/** A pipe into [pair] whose both ends close on exec. Returns 0 or errno. */
private fun pipe(state: MemorySegment, pair: MemorySegment, nonblockingRead: Boolean): Int {
    if (Libc.pipe2.invokeWithArguments(state, pair, OpenFlag.CLOEXEC.bit) as Int != 0) return Libc.errno(state)
    val nonblocking = OpenFlag.NONBLOCK.bit.toLong()
    if (nonblockingRead &&
        Libc.fcntl.invokeWithArguments(state, pair.getAtIndex(JAVA_INT, 0), FcntlCommand.SETFL.code, nonblocking)
            as Int != 0
    ) {
        val failure = Libc.errno(state)
        closeFd(pair.getAtIndex(JAVA_INT, 0))
        closeFd(pair.getAtIndex(JAVA_INT, 1))
        return failure
    }
    return 0
}

/**
 * Starts [program] through kern's spawn helper with the child ends of [fds] as its stdin, stdout and stderr. The helper
 * opens its own pidfd and sends it back, then becomes [program] in a process group of its own, keeping its pid, so the
 * pidfd can never name another process.
 */
private fun spawn(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
    fds: StartFds,
    overrides: HelperOverrides? = testHelper.get(),
): Result<Spawned, ExecError.StartError> {
    overrides?.path?.let {
        return spawn(command, name, program, environment, fds, overrides, HelperStart(it.toString(), file = it))
    }
    if (overrides?.cache == null && (overrides?.cacheFolder != null || overrides?.memfd == false)) {
        val made = when (val answer = makeSpawnHelper(overrides.cacheFolder, overrides.memfd)) {
            is Ok -> answer.value
            is Err -> return answer
        }
        try {
            return spawn(command, name, program, environment, fds, overrides, HelperStart(made))
        } finally {
            made.close()
        }
    }
    val helper = when (val made = (overrides?.cache ?: spawnHelper).get()) {
        is Ok -> made.value
        is Err -> return made
    }
    return spawn(command, name, program, environment, fds, overrides, HelperStart(helper))
}

/**
 * How the spawn helper is started: by [path], with [fd] moved first to the descriptor that path names, if any; [file]
 * is the file it was read from, null for a memfd.
 */
private class HelperStart(
    val path: String,
    val fd: Int = -1,
    val file: Path?,
) {
    constructor(helper: SpawnHelperFd) : this("/proc/self/fd/$HELPER_IMAGE", helper.fd, helper.file)
}

// Kept below the descriptors the start closes before its exec, which would otherwise close the one being run.
private const val HELPER_IMAGE = HELPER_SOCKET + 1

private fun spawn(
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
    fds: StartFds,
    overrides: HelperOverrides?,
    helper: HelperStart,
): Result<Spawned, ExecError.StartError> = Arena.ofConfined().use { arena ->
    val state = arena.allocate(Libc.stateLayout)
    val pair = arena.allocate(JAVA_INT, 2)
    val type = SOCK_SEQPACKET or DescriptorFlag.CLOEXEC.bit
    if (Libc.socketpair.invokeWithArguments(state, AF_UNIX, type, 0, pair) as Int != 0) {
        return@use Err(command.startFailed(Libc.errno(state)))
    }
    val parentEnd = pair.getAtIndex(JAVA_INT, 0)
    val pairedEnd = pair.getAtIndex(JAVA_INT, 1)
    // Below the helper socket a move overwrites it; on it, dup2 onto itself keeps close-on-exec on older glibc.
    val childEnd = Libc.duplicate(state, pairedEnd, HELPER_SOCKET + 1L)
    val moveFailure = if (childEnd < 0) Libc.errno(state) else 0
    closeFd(pairedEnd)
    if (childEnd < 0) {
        closeFd(parentEnd)
        return@use Err(command.startFailed(moveFailure))
    }
    val started = startHelper(arena, helper, overrides?.protocol ?: SPAWN_HELPER_PROTOCOL, fds, childEnd)
    closeFd(childEnd)
    try {
        when (started) {
            is Err -> Err(helperSpawnFailed(command.argv, helper.file, started.error.errno))
            is Ok -> {
                val messageBytes = overrides?.messageBytes ?: HELPER_MESSAGE_BYTES
                handOver(arena, command, name, program, environment, messageBytes, started.value, parentEnd)
            }
        }
    } finally {
        closeFd(parentEnd)
    }
}

/**
 * Starts [helper], asking for [protocol], with [fds] as its stdin, stdout and stderr and [socket] at [HELPER_SOCKET]:
 * its pid, or the errno that kept it from starting.
 */
private fun startHelper(
    arena: Arena,
    helper: HelperStart,
    protocol: Int,
    fds: StartFds,
    socket: Int,
): Result<Int, HelperNotStarted> {
    val actions = arena.allocate(FILE_ACTIONS_BYTES, 16)
    var failure = Libc.fileActionsInit.invokeWithArguments(actions) as Int
    if (failure != 0) return Err(HelperNotStarted(failure))
    try {
        val moves = listOf(fds.stdinChild to 0, fds.stdoutChild to 1, fds.stderrChild to 2, socket to HELPER_SOCKET)
        val image = if (helper.fd >= 0) listOf(helper.fd to HELPER_IMAGE) else emptyList()
        for ((from, to) in moves + image) {
            failure = Libc.addDup2.invokeWithArguments(actions, from, to) as Int
            if (failure != 0) return Err(HelperNotStarted(failure))
        }
        Libc.addCloseFrom?.let { addCloseFrom ->
            failure = addCloseFrom.invokeWithArguments(actions, HELPER_IMAGE + 1) as Int
            if (failure != 0) return Err(HelperNotStarted(failure))
        }
        val pid = arena.allocate(JAVA_INT)
        failure = Libc.posixSpawn.invokeWithArguments(
            pid,
            cString(arena, helper.path),
            actions,
            MemorySegment.NULL,
            cStrings(arena, listOf(helper.path, "$protocol", "$HELPER_SOCKET").map { it.encodeUtf8() }),
            cStrings(arena, emptyList()),
        ) as Int
        return if (failure != 0) Err(HelperNotStarted(failure)) else Ok(pid.get(JAVA_INT, 0))
    } finally {
        val _ = Libc.fileActionsDestroy.invokeWithArguments(actions)
    }
}

/**
 * Sends the start to the helper [pid] on [socket] in messages of at most [messageBytes], then takes its pidfd and waits
 * for it to become [program]: the child with its pidfd, or why it did not start, the helper reaped.
 */
private fun handOver(
    arena: Arena,
    command: Command,
    name: String,
    program: String,
    environment: List<ByteArray>,
    messageBytes: Int,
    pid: Int,
    socket: Int,
): Result<Spawned, ExecError.StartError> {
    val state = arena.allocate(Libc.stateLayout)
    val unsent = send(arena, state, socket, startRequest(command, program, environment), messageBytes)
    // A helper that refused before reading all of it may have closed its end with its reason still waiting to be read.
    val gone = unsent == Errno.EPIPE.linux || unsent == Errno.ECONNRESET.linux
    if (unsent != 0 && !gone) {
        // It still waits for the rest of the start, so waiting for it to end would wait forever.
        endHelper(arena, state, pid)
        return Err(command.startFailed(unsent))
    }
    val greeting = when (val reply = receive(arena, state, socket)) {
        is HelperMessage -> reply
        HelperReply.Closed -> return Err(helperEnded(command.argv, reapHelper(arena, pid)))
        is HelperReply.Failed -> {
            // With the whole start sent it may be running the program, whose end is no answer about the helper.
            endHelper(arena, state, pid)
            return Err(command.startFailed(reply.errno))
        }
    }
    // A helper that sent something kern cannot use may keep running, so waiting for it alone could wait forever.
    fun failed(error: ExecError.StartError): Err<ExecError.StartError> {
        if (greeting.fd >= 0) closeFd(greeting.fd)
        endHelper(arena, state, pid)
        return Err(error)
    }
    val refused = unusable(HelperProblem.Refused)
    if (greeting.cut || greeting.refused()) return failed(refused)
    val report = receive(arena, state, socket) as? HelperMessage ?: return Ok(Spawned(pid, greeting.fd))
    if (report.cut) return failed(refused)
    val step = startStepOf(report.int(0), directory = HELPER_STEP_DIRECTORY, program = HELPER_STEP_PROGRAM)
    return failed(command.startFailure(step, report.int(4), name, program))
}

/** The start the helper reads: flags, the program, the working directory if any, the arguments and the environment. */
private fun startRequest(
    command: Command,
    program: String,
    environment: List<ByteArray>,
): ByteArray {
    val body = ByteArrayOutputStream()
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

/** Sends [request] on [socket] in messages of at most [messageBytes]: 0, or the errno that stopped it. */
private fun send(
    arena: Arena,
    state: MemorySegment,
    socket: Int,
    request: ByteArray,
    messageBytes: Int,
): Int {
    var at = 0
    while (at < request.size) {
        val size = minOf(messageBytes, request.size - at)
        val chunk = arena.allocate(size.toLong()).copyFrom(MemorySegment.ofArray(request.copyOfRange(at, at + size)))
        val written = Libc.write.invokeWithArguments(state, socket, chunk, size.toLong()) as Long
        if (written < 0) {
            val errno = Libc.errno(state)
            if (errno == Errno.EINTR.linux) continue
            return errno
        }
        at += size
    }
    return 0
}

/** What a read of the helper's socket gave: one of its [HelperMessage]s, its end [Closed], or the read [Failed]. */
private sealed interface HelperReply {
    data object Closed : HelperReply

    class Failed(val errno: Int) : HelperReply
}

/** One message the helper sent: its [size] bytes, a descriptor it passed or -1, and whether it was [cut] short. */
private class HelperMessage(
    private val bytes: MemorySegment,
    private val size: Long,
    val fd: Int,
    val cut: Boolean,
) : HelperReply {
    fun int(at: Long): Int = bytes.get(JAVA_INT, at)

    /** Whether the helper refused the start with this message; its greeting is a single zero byte. */
    fun refused(): Boolean = size >= 1 && bytes.get(JAVA_BYTE, 0).toInt() == SPAWN_HELPER_REFUSED
}

/** The next message on [socket], a passed descriptor made close-on-exec. */
private fun receive(
    arena: Arena,
    state: MemorySegment,
    socket: Int,
): HelperReply {
    val data = arena.allocate(HELPER_REFUSAL_BYTES, 8)
    val vector = arena.allocate(SocketMessage.IOVEC)
    vector.set(ADDRESS, SocketMessage.IOV_BASE, data)
    vector.set(JAVA_LONG, SocketMessage.IOV_LEN, HELPER_REFUSAL_BYTES)
    val fdBytes = Int.SIZE_BYTES.toLong()
    val controlSpace = SocketMessage.cmsgSpace(fdBytes)
    val control = arena.allocate(controlSpace, SocketMessage.CMSGHDR.byteAlignment())
    val header = arena.allocate(SocketMessage.MSGHDR)
    header.set(ADDRESS, SocketMessage.MSG_IOV, vector)
    header.set(JAVA_LONG, SocketMessage.MSG_IOVLEN, 1L)
    header.set(ADDRESS, SocketMessage.MSG_CONTROL, control)
    header.set(JAVA_LONG, SocketMessage.MSG_CONTROLLEN, controlSpace)
    var received: Long
    var errno: Int
    var reset = false
    while (true) {
        received = Libc.recvmsg.invokeWithArguments(state, socket, header, MessageFlag.CMSG_CLOEXEC.bit) as Long
        errno = if (received < 0) Libc.errno(state) else 0
        if (errno == Errno.EINTR.linux) continue
        // A helper that closed with part of the start unread resets the socket, reported once ahead of its messages.
        if (errno == Errno.ECONNRESET.linux && !reset) {
            reset = true
            continue
        }
        break
    }
    if (received < 0) return HelperReply.Failed(errno)
    if (received == 0L) return HelperReply.Closed
    val passed = header.get(JAVA_LONG, SocketMessage.MSG_CONTROLLEN) >= SocketMessage.cmsgLen(fdBytes) &&
        control.get(JAVA_INT, SocketMessage.CMSG_LEVEL) == SOL_SOCKET &&
        control.get(JAVA_INT, SocketMessage.CMSG_TYPE) == SCM_RIGHTS
    val cut = header.get(JAVA_INT, SocketMessage.MSG_FLAGS) and MessageFlag.TRUNC.bit != 0
    return HelperMessage(data, received, if (passed) control.get(JAVA_INT, SocketMessage.CMSG_DATA) else -1, cut)
}

/** Ends the helper [pid], whether it still waits for the start or already runs the program, and reaps it. */
private fun endHelper(
    arena: Arena,
    state: MemorySegment,
    pid: Int,
) {
    val _ = Libc.kill.invokeWithArguments(state, pid, Signal.Kill.number)
    val _ = reapHelper(arena, pid)
}

/** Waits for the helper [pid] to end, and reaps it: how it ended, or null when it could not be waited for. */
private fun reapHelper(
    arena: Arena,
    pid: Int,
): HelperEnd? = when (val waited = FfmCalls(arena).awaitChild(pidfd = -1, pid, keep = false)) {
    is Waited.Ended -> HelperEnd(waited.code == WaitNumber.CLD_EXITED.linux, waited.status)
    is Waited.Failed -> null
}

/** How the spawn helper ended before its program ran: with the exit code [value] when [exited], else by signal. */
internal data class HelperEnd(
    val exited: Boolean,
    val value: Int,
)

/** Why a start of [argv] failed whose helper ended as [end] before its greeting; [end] is null if not waited for. */
internal fun helperEnded(
    argv: List<String>,
    end: HelperEnd?,
): ExecError.StartError = when {
    end == null || end.exited -> unusable(HelperProblem.Refused)
    // Ended from outside, as by a Ctrl-C at that moment: this start failed, not every start.
    else -> ExecError.StartFailed(argv, SystemCause.Interrupted, errno = null)
}

/** The [errno] that kept the spawn helper from starting. */
private class HelperNotStarted(val errno: Int) : ResultError

/** Why the spawn helper read from [file], null for a memfd, could not be started with [errno], for [argv]. */
internal fun helperSpawnFailed(
    argv: List<String>,
    file: Path?,
    errno: Int,
): ExecError.StartError = when (Errno.fromLinuxOrNull(errno)) {
    // The file itself cannot run, so no start can; anything else, such as a process limit, fails this start alone.
    Errno.ENOENT, Errno.EACCES, Errno.EPERM, Errno.ENOEXEC ->
        unusable(HelperProblem.NotRunnable, file, SystemCause.ofErrno(errno), errno)
    else -> ExecError.StartFailed(argv, SystemCause.ofErrno(errno), errno)
}

/** kern's spawn helper for this process, made once, or why it cannot be used yet. */
private val spawnHelper = SpawnHelperCache { makeSpawnHelper() }

/** kern's spawn helper in a memfd unless [memfd] is false, else in [cacheFolder], this user's cache folder if null. */
private fun makeSpawnHelper(
    cacheFolder: Path? = null,
    memfd: Boolean = true,
): Result<SpawnHelperFd, ExecError.Unsupported> {
    val helper = Libc::class.java.classLoader.getResourceAsStream(SPAWN_HELPER_RESOURCE)?.use { it.readBytes() }
    return spawnHelperFor(cache = { cacheFolder?.let(::Ok) ?: cacheHome() }, helper, memfd)
}

private fun cacheHome(): Result<Path, ExecError.Unsupported> = cacheHomeOf(BaseDirsFactory().create())

/** The cache folder [dirs] names, or why it names none. */
internal fun cacheHomeOf(dirs: Result<BaseDirs, DirsError>): Result<Path, ExecError.Unsupported> = when (dirs) {
    is Ok -> Ok(Paths.get(dirs.value.cacheHome.toString()))
    is Err -> Err(ExecError.Unsupported.CacheFolderUnknown(dirs.error))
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
private fun writeStdin(
    fd: Int,
    bytes: ByteArray,
    events: ChildEvents,
    write: ((ByteArray) -> ExecError.StdinFailed?)?,
) {
    val failure = try {
        events.reached(ChildStep.WriteStdin)
        if (write != null) write(bytes) else Arena.ofConfined().use { arena -> writeAll(arena, fd, bytes) }
    } catch (bug: Throwable) {
        // Recorded before the close below, which may let the child end.
        events.crashed(bug)
        return
    } finally {
        closeFd(fd)
    }
    if (failure != null) events.stdinFailed(failure)
}

/** Writes all of [bytes] to [fd]. Returns null when done or the child closed its end, else why not. */
private fun writeAll(arena: Arena, fd: Int, bytes: ByteArray): ExecError.StdinFailed? {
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
            when (Errno.fromLinuxOrNull(errno)) {
                Errno.EINTR -> continue
                Errno.EPIPE -> return null
                else -> return ExecError.StdinFailed(SystemCause.ofErrno(errno), errno)
            }
        }
        written += size
    }
    return null
}

internal fun closeFd(fd: Int) {
    if (fd >= 0) {
        val _ = Libc.close.invokeWithArguments(fd)
    }
}
