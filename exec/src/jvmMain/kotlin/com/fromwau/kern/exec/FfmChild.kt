package com.fromwau.kern.exec

import com.fromwau.kern.dirs.BaseDirs
import com.fromwau.kern.dirs.BaseDirsFactory
import com.fromwau.kern.dirs.DirsError
import com.fromwau.kern.ffm.AF_UNIX
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.ControlMessage
import com.fromwau.kern.ffm.DescriptorFlag
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.LINUX_MSG_CMSG_CLOEXEC
import com.fromwau.kern.ffm.MessageFlag
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.SocketMessage
import com.fromwau.kern.ffm.SocketType
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.ffm.libcHandleOrNull
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.text.encodeUtf8
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.util.concurrent.atomic.AtomicReference
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.io.writeIntLe

// glibc's size is 80; the room beyond costs nothing.
private const val FILE_ACTIONS_BYTES = 256L

/** The libc calls a child needs, each capturing errno where its failure is reported. */
internal object Libc {
    private val errnoState = CapturedErrno.OPTION

    /** libc's `char **environ`. */
    val environ: MemorySegment =
        Linker.nativeLinker().defaultLookup().find("environ").orElseThrow().reinterpret(ADDRESS.byteSize())

    private fun variadicFrom(index: Int) = Linker.Option.firstVariadicArg(index)

    val pipe2 = libcHandle("pipe2", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), errnoState)
    val open = libcHandle(
        "open",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        variadicFrom(2),
    )
    val fcntl = libcHandle(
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

    val eventfd = libcHandle("eventfd", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    val close = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    val read = libcHandle("read", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), errnoState)
    val write = libcHandle("write", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG), errnoState)
    val poll = libcHandle("poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT), errnoState)
    val ioctl = libcHandle(
        "ioctl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS),
        errnoState,
        variadicFrom(2),
    )
    val waitid = libcHandle(
        "waitid",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    val kill = libcHandle("kill", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT), errnoState)
    val faccessat = libcHandle(
        "faccessat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
    )
    val socketpair = libcHandle(
        "socketpair",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    val recvmsg = libcHandle("recvmsg", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_INT), errnoState)

    val posixSpawn = libcHandle(
        "posix_spawn",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS),
    )

    val fileActionsInit = libcHandle("posix_spawn_file_actions_init", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    val fileActionsDestroy = libcHandle("posix_spawn_file_actions_destroy", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    val addDup2 = libcHandle(
        "posix_spawn_file_actions_adddup2",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
    )

    // glibc 2.27 on.
    val memfdCreate = libcHandleOrNull("memfd_create", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT), errnoState)

    // glibc 2.34 on: without it a descriptor not close-on-exec stays open in the helper until it runs the program.
    val addCloseFrom = libcHandleOrNull(
        "posix_spawn_file_actions_addclosefrom_np",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT),
    )
}

/** Loads every libc call, which throws when the JDK refuses this library native access. */
internal fun loadLibc() {
    val _ = Libc.close
}

internal actual fun inheritedEnvironment(): List<ByteArray> {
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

/**
 * What a test changes about the spawn helpers started while it is set, each null field kept as kern has it: the
 * [protocol] version asked for, the helper's [path], the [cache] it is kept in, the [cacheFolder] it falls back to,
 * [noMemfd] to keep it out of a memfd, and the [messageBytes] the start is sent in.
 */
internal data class HelperOverrides(
    val protocol: Int? = null,
    val path: Path? = null,
    val cache: SpawnHelperCache? = null,
    val cacheFolder: Path? = null,
    val noMemfd: NoMemfd? = null,
    val messageBytes: Int? = null,
)

/**
 * Why a test lets no memfd hold the spawn helper: the system [Refused] an executable one, or the C library is [Missing]
 * memfd_create.
 */
internal enum class NoMemfd { Refused, Missing }

internal val testHelper = AtomicReference<HelperOverrides?>(null)

/** [ChildStarter] through libc by FFM, starting each child through kern's spawn helper. */
internal object FfmStarter : ChildStarter {
    override fun startCalls(): ChildCalls = FfmCalls(Arena.ofAuto())

    override fun <T> streamCalls(body: (StreamCalls) -> T): T = Arena.ofConfined().use { body(FfmStreamCalls(it)) }

    /** Starts a daemon thread, so a child still running never keeps this process from exiting. */
    override fun startThread(
        command: Command,
        role: String,
        events: ChildEvents,
        body: () -> Unit,
    ): ExecError.StartError? {
        val thread = Thread(body, "kern-exec-$role").apply { isDaemon = true }
        return try {
            events.reached(ChildStep.ThreadStart)
            thread.start()
            null
        } catch (_: OutOfMemoryError) {
            // How the JVM reports any refusal of pthread_create, a thread limit or no stack memory, with no errno.
            ExecError.StartFailed(command.argv, SystemCause.NoResources, errno = null)
        }
    }

    override fun <T> readerCalls(body: (ChildCalls) -> T): T = Arena.ofConfined().use { body(FfmCalls(it)) }

    /**
     * A child that closed its input gives EPIPE, which ends the write and is no error; the JVM keeps SIGPIPE from
     * ending this process.
     */
    override fun writeAll(
        fd: Int,
        bytes: ByteArray,
    ): ExecError.StdinFailed? = Arena.ofConfined().use { writeAllWith(it, fd, bytes) }.also { closeFd(fd) }

    override fun spawn(
        command: Command,
        name: OsString,
        program: Path,
        environment: List<ByteArray>,
        fds: StartFds,
    ): Result<Spawned, ExecError.StartError> = spawnByHelper(command, name, program, environment, fds)
}

/** [StreamCalls] through libc by FFM, passing memory from [arena]. */
private class FfmStreamCalls(private val arena: Arena) : StreamCalls {
    private val state = CapturedErrno.allocate(arena)
    private val pair = arena.allocate(JAVA_INT, 2)

    override fun pipe(
        nonblockingRead: Boolean,
        ends: IntArray,
    ): Int {
        if (Libc.pipe2.invokeWithArguments(state, pair, OpenFlag.CLOEXEC.bit) as Int != 0) return CapturedErrno.of(state)
        val read = pair.getAtIndex(JAVA_INT, 0)
        val write = pair.getAtIndex(JAVA_INT, 1)
        val nonblocking = OpenFlag.NONBLOCK.bit.toLong()
        if (nonblockingRead &&
            Libc.fcntl.invokeWithArguments(state, read, FcntlCommand.SETFL.code, nonblocking) as Int != 0
        ) {
            val failure = CapturedErrno.of(state)
            closeFd(read)
            closeFd(write)
            return failure
        }
        ends[0] = read
        ends[1] = write
        return 0
    }

    override fun openDevNull(write: Boolean): CallAnswer {
        val flags = (if (write) OpenFlag.WRONLY else OpenFlag.RDONLY).bit or OpenFlag.CLOEXEC.bit
        return opened(Libc.open.invokeWithArguments(state, arena.allocateFrom("/dev/null"), flags, 0) as Int)
    }

    override fun duplicate(fd: Int): CallAnswer = opened(Libc.duplicate(state, fd, 3L))

    override fun openOutputFile(
        path: Path,
        append: Boolean,
    ): CallAnswer {
        val created = OpenFlag.WRONLY.bit or OpenFlag.CREAT.bit or OpenFlag.NOCTTY.bit or OpenFlag.CLOEXEC.bit
        val flags = created or (if (append) OpenFlag.APPEND else OpenFlag.TRUNC).bit
        val name = cString(arena, path.encodedBytes())
        return opened(Libc.open.invokeWithArguments(state, name, flags, NEW_FILE_MODE) as Int)
    }

    override fun eventfd(): CallAnswer {
        val flags = DescriptorFlag.CLOEXEC.bit or DescriptorFlag.NONBLOCK.bit
        return opened(Libc.eventfd.invokeWithArguments(state, 0, flags) as Int)
    }

    private fun opened(fd: Int): CallAnswer = if (fd >= 0) CallAnswer.of(fd) else CallAnswer.failed(CapturedErrno.of(state))
}

/**
 * Starts [program] through kern's spawn helper with the child ends of [fds] as its stdin, stdout and stderr. The helper
 * opens its own pidfd and sends it back, then becomes [program] in a process group of its own, keeping its pid, so the
 * pidfd can never name another process.
 */
private fun spawnByHelper(
    command: Command,
    name: OsString,
    program: Path,
    environment: List<ByteArray>,
    fds: StartFds,
    overrides: HelperOverrides? = testHelper.get(),
): Result<Spawned, ExecError.StartError> {
    overrides?.path?.let {
        return spawn(command, name, program, environment, fds, overrides, HelperStart(it.encodedBytes(), file = it))
    }
    if (overrides?.cache == null && (overrides?.cacheFolder != null || overrides?.noMemfd != null)) {
        val made = when (val answer = makeSpawnHelper(overrides.cacheFolder, memfd = overrides.noMemfd == null)) {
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
    val path: ByteArray,
    val fd: Int = -1,
    val file: Path?,
) {
    constructor(helper: SpawnHelperFd) : this("/proc/self/fd/$HELPER_IMAGE".encodeUtf8(), helper.fd, helper.file)
}

// Kept below the descriptors the start closes before its exec, which would otherwise close the one being run.
private const val HELPER_IMAGE = HELPER_SOCKET + 1

private fun spawn(
    command: Command,
    name: OsString,
    program: Path,
    environment: List<ByteArray>,
    fds: StartFds,
    overrides: HelperOverrides?,
    helper: HelperStart,
): Result<Spawned, ExecError.StartError> = Arena.ofConfined().use { arena ->
    val state = CapturedErrno.allocate(arena)
    val pair = arena.allocate(JAVA_INT, 2)
    val type = SocketType.SEQPACKET.code or DescriptorFlag.CLOEXEC.bit
    if (Libc.socketpair.invokeWithArguments(state, AF_UNIX, type, 0, pair) as Int != 0) {
        return@use Err(command.startFailed(CapturedErrno.of(state)))
    }
    val parentEnd = pair.getAtIndex(JAVA_INT, 0)
    val childEnd = pair.getAtIndex(JAVA_INT, 1)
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

/** Descriptor [from] of this process, placed at number [to] in the helper. */
private data class Move(val from: Int, val to: Int)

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
    val moves = listOf(
        Move(from = fds.stdinChild, to = 0),
        Move(from = fds.stdoutChild, to = 1),
        Move(from = fds.stderrChild, to = 2),
        Move(from = socket, to = HELPER_SOCKET),
    ) + if (helper.fd >= 0) listOf(Move(from = helper.fd, to = HELPER_IMAGE)) else emptyList()
    // A source among the targets could be overwritten by an earlier move, or be moved onto itself, which keeps
    // close-on-exec on older glibc.
    val state = CapturedErrno.allocate(arena)
    val copies = mutableListOf<Int>()
    try {
        val above = moves.map { move ->
            if (move.from > HELPER_IMAGE) return@map move
            val copy = Libc.duplicate(state, move.from, HELPER_IMAGE + 1L)
            if (copy < 0) return Err(HelperNotStarted(CapturedErrno.of(state)))
            copies += copy
            move.copy(from = copy)
        }
        return posixSpawnHelper(arena, helper, protocol, above)
    } finally {
        copies.forEach(::closeFd)
    }
}

/**
 * Starts [helper], asking for [protocol], with each descriptor of [moves] at its number and every one above those
 * closed: its pid, or the errno that kept it from starting.
 */
private fun posixSpawnHelper(
    arena: Arena,
    helper: HelperStart,
    protocol: Int,
    moves: List<Move>,
): Result<Int, HelperNotStarted> {
    val actions = arena.allocate(FILE_ACTIONS_BYTES, 16)
    var failure = Libc.fileActionsInit.invokeWithArguments(actions) as Int
    if (failure != 0) return Err(HelperNotStarted(failure))
    try {
        for ((val from, val to) in moves) {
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
            cStrings(arena, listOf(helper.path, "$protocol".encodeUtf8(), "$HELPER_SOCKET".encodeUtf8())),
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
    name: OsString,
    program: Path,
    environment: List<ByteArray>,
    messageBytes: Int,
    pid: Int,
    socket: Int,
): Result<Spawned, ExecError.StartError> {
    val state = CapturedErrno.allocate(arena)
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
    val step = StartStep.fromOrNull(report.int(0))
    return failed(command.startFailure(step, report.int(4), name, program))
}

/** The start the helper reads: flags, the program, the working directory if any, the arguments and the environment. */
private fun startRequest(
    command: Command,
    program: Path,
    environment: List<ByteArray>,
): ByteArray {
    val body = Buffer()
    fun field(bytes: ByteArray) {
        body.writeIntLe(bytes.size)
        body.write(bytes)
    }
    val directory = command.workingDirectory?.encodedBytes()
    body.writeIntLe(
        (if (command.newSession) SpawnRequestFlag.NewSession.bit else 0) or
            (if (directory != null) SpawnRequestFlag.HasDirectory.bit else 0),
    )
    field(program.encodedBytes())
    directory?.let(::field)
    body.writeIntLe(command.argv.size)
    command.argv.forEach { field(it.encodedBytes()) }
    body.writeIntLe(environment.size)
    environment.forEach(::field)
    val request = Buffer()
    request.writeIntLe(body.size.toInt())
    request.transferFrom(body)
    return request.readByteArray()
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
            val errno = CapturedErrno.of(state)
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
        received = Libc.recvmsg.invokeWithArguments(state, socket, header, LINUX_MSG_CMSG_CLOEXEC) as Long
        errno = if (received < 0) CapturedErrno.of(state) else 0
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
        control.get(JAVA_INT, SocketMessage.CMSG_LEVEL) == ControlMessage.RIGHTS.level &&
        control.get(JAVA_INT, SocketMessage.CMSG_TYPE) == ControlMessage.RIGHTS.type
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
    argv: List<OsString>,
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
    argv: List<OsString>,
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
    is Ok -> Ok(dirs.value.cacheHome)
    is Err -> Err(ExecError.Unsupported.CacheFolderUnknown(dirs.error))
}

/** A null-terminated C array of [strings], freed with [arena]. */
internal fun cStrings(arena: Arena, strings: List<ByteArray>): MemorySegment {
    val array = arena.allocate(ADDRESS, strings.size + 1L)
    strings.forEachIndexed { index, bytes -> array.setAtIndex(ADDRESS, index.toLong(), cString(arena, bytes)) }
    array.setAtIndex(ADDRESS, strings.size.toLong(), MemorySegment.NULL)
    return array
}

/** Writes all of [bytes] to [fd]. Returns null when done or the reader closed its end, else why not. */
internal fun writeAllWith(arena: Arena, fd: Int, bytes: ByteArray): ExecError.StdinFailed? {
    val state = CapturedErrno.allocate(arena)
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
            val errno = CapturedErrno.of(state)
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
