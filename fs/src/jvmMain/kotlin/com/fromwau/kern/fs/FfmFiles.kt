package com.fromwau.kern.fs

import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.currentLinuxCpu
import com.fromwau.kern.host.currentLinuxFfmProblem
import com.fromwau.kern.host.effectiveUserId
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.lang.invoke.MethodHandle
import java.lang.invoke.VarHandle
import java.nio.charset.Charset
import kotlin.time.Instant
import kotlinx.io.Buffer
import kotlinx.io.files.Path

/** The `open` flags fs passes, whose values differ between x86_64 and aarch64 for the last two. */
internal enum class OpenFlag(
    val x86: Int,
    val arm: Int,
) {
    RDONLY(0, 0),
    NONBLOCK(0x800, 0x800),
    CLOEXEC(0x80000, 0x80000),
    DIRECTORY(0x10000, 0x4000),
    NOFOLLOW(0x20000, 0x8000),
    ;

    val bit: Int get() = if (currentLinuxCpu == LinuxCpu.Aarch64) arm else x86
}

/** The errno values fs tells apart on Linux, the same on x86_64 and aarch64. */
internal enum class FsErrno(val number: Int) {
    EPERM(1),
    ENOENT(2),
    EINTR(4),
    ENXIO(6),
    EACCES(13),
    ENOTDIR(20),
    ENOSPC(28),
    EROFS(30),
    ELOOP(40),
    EDQUOT(122),
    ;

    companion object {
        fun fromOrNull(number: Int): FsErrno? = entries.firstOrNull { it.number == number }
    }
}

/** Linux's value for the errno [name] kern types. */
private fun linuxErrnoValue(name: Errno): Int = FsErrno.valueOf(name.name).number

private const val AT_EMPTY_PATH = 0x1000
private const val AT_SYMLINK_NOFOLLOW = 0x100
private const val STATX_BASIC_STATS = 0x7ff
private const val F_GETFL = 3
private const val F_SETFL = 4
private const val READ_CHUNK_BYTES = 8192L

// struct statx, the same on every Linux CPU.
private const val STATX_BYTES = 256L
private const val STATX_NLINK = 16L
private const val STATX_UID = 20L
private const val STATX_MODE = 28L
private const val STATX_SIZE = 40L
private const val STATX_CTIME = 96L
private const val STATX_MTIME = 112L
private const val TIMESTAMP_NANOS = 8L

/** The libc calls fs makes itself on Linux, each capturing errno. */
internal class FfmFiles private constructor() {
    private val linker = Linker.nativeLinker()
    private val errnoState = Linker.Option.captureCallState("errno")
    private val stateLayout = Linker.Option.captureStateLayout()
    private val errnoHandle: VarHandle = stateLayout.varHandle(MemoryLayout.PathElement.groupElement("errno"))

    private fun handle(name: String, descriptor: FunctionDescriptor, vararg options: Linker.Option): MethodHandle =
        linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), descriptor, *options)

    private val openat = handle(
        "openat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(3),
    )
    private val statx = handle(
        "statx",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val fcntl = handle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(2),
    )
    private val readCall = handle(
        "read",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val strerror = handle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))
    private val closeCall = handle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))

    private fun MemorySegment.errno(): Int = errnoHandle.get(this, 0L) as Int

    /** [name] opened in the folder open as [folder], or at [name] itself for [AT_FDCWD]: the descriptor, or errno. */
    fun openAt(
        folder: Int,
        name: String,
        flags: Int,
    ): Opened = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val path = arena.allocateFrom(name, pathCharset)
        var fd: Int
        do {
            fd = openat.invokeWithArguments(state, folder, path, flags, 0) as Int
        } while (fd < 0 && state.errno() == FsErrno.EINTR.number)
        if (fd >= 0) Opened.Fd(fd) else Opened.Failed(state.errno())
    }

    fun close(fd: Int) {
        val _ = closeCall.invokeWithArguments(fd) as Int
    }

    /** What is at [name] in the folder open as [folder], a link there described as the link, or throws why not. */
    fun ownInfoAt(
        folder: Int,
        name: String,
        about: Path,
    ): FileInfo = statxOrThrow(folder, name, AT_SYMLINK_NOFOLLOW, about)

    /** What is at [path], a link followed only when [followLinks], or throws why not: NotFound for ENOTDIR too. */
    fun infoAt(
        path: Path,
        followLinks: Boolean,
    ): FileInfo = statxOrThrow(AT_FDCWD, path.toString(), if (followLinks) 0 else AT_SYMLINK_NOFOLLOW, path)

    /** What the file open as [fd] is, or throws why not; [about] names it in that. */
    fun infoOf(
        fd: Int,
        about: Path,
    ): FileInfo = statxOrThrow(fd, "", AT_EMPTY_PATH, about)

    private fun statxOrThrow(
        folder: Int,
        name: String,
        flags: Int,
        about: Path,
    ): FileInfo = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val buffer = arena.allocate(STATX_BYTES)
        val path = arena.allocateFrom(name, pathCharset)
        val done = statx.invokeWithArguments(state, folder, path, flags, STATX_BASIC_STATS, buffer)
        if (done as Int != 0) throw failure(state.errno(), about)
        buffer.toFileInfo()
    }

    /**
     * Opens [path] for reading as Linux native does: anything but a regular file, or with [streams] a FIFO or a
     * character device, is refused with [NotRegularFileFailure], and without [streams] the open never waits on a FIFO.
     * With [followLinks] false, a link at its last name fails the open. Throws why it could not open.
     */
    fun openSource(
        path: Path,
        followLinks: Boolean,
        streams: Boolean,
    ): FileSource {
        val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
        if (streams) {
            // Looked at first, so a waiting open never reaches a socket or a block device.
            val type = typeThere(path, followLinks)
            if (type != null && !type.isReadable(streams)) throw NotRegularFileFailure(type)
        }
        val waiting = if (streams) 0 else OpenFlag.NONBLOCK.bit
        val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit or noFollow or waiting
        val fd = when (val opened = openAt(AT_FDCWD, path.toString(), flags)) {
            is Opened.Fd -> opened.fd
            is Opened.Failed -> {
                // An open for a device with nothing behind it, such as the terminal of a process that has none.
                if (opened.errno == FsErrno.ENXIO.number) {
                    val type = typeThere(path, followLinks) ?: FileType.Other
                    if (!type.isReadable(streams)) throw NotRegularFileFailure(type)
                }
                throw failure(opened.errno, path)
            }
        }
        val refusal = try {
            val type = infoOf(fd, path).type
            when {
                !type.isReadable(streams) -> NotRegularFileFailure(type)
                // Waiting switched back on once the file is known to be regular, which ignores it anyway.
                !streams -> unblock(fd, path)
                else -> null
            }
        } catch (e: Exception) {
            e
        }
        if (refusal != null) {
            close(fd)
            throw refusal
        }
        return DescriptorSource(this, fd, path)
    }

    /** What is at [path], a link followed only when [followLinks]; null when it cannot be looked up. */
    private fun typeThere(
        path: Path,
        followLinks: Boolean,
    ): FileType? = try {
        statxOrThrow(AT_FDCWD, path.toString(), if (followLinks) 0 else AT_SYMLINK_NOFOLLOW, path).type
    } catch (_: Exception) {
        null
    }

    /** Clears `O_NONBLOCK` on [fd], answering why it could not, or null. */
    private fun unblock(
        fd: Int,
        path: Path,
    ): Exception? = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val status = fcntl.invokeWithArguments(state, fd, F_GETFL, 0) as Int
        val cleared = status >= 0 &&
            fcntl.invokeWithArguments(state, fd, F_SETFL, status and OpenFlag.NONBLOCK.bit.inv()) as Int >= 0
        if (cleared) null else failure(state.errno(), path)
    }

    /** Up to [byteCount] bytes from [fd] into [sink]: how many, or -1 at the end; throws why it could not read. */
    fun read(
        fd: Int,
        sink: Buffer,
        byteCount: Long,
        path: Path,
    ): Long = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val chunk = arena.allocate(minOf(byteCount, READ_CHUNK_BYTES))
        var count: Long
        do {
            count = readCall.invokeWithArguments(state, fd, chunk, chunk.byteSize()) as Long
            if (count < 0 && state.errno() != FsErrno.EINTR.number) throw failure(state.errno(), path)
        } while (count < 0)
        if (count == 0L) return -1L
        sink.write(chunk.asSlice(0, count).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE))
        count
    }

    /** [errno] from a call on [about] as the failure fs types by its cause; a path through a file is not found. */
    private fun failure(
        errno: Int,
        about: Path,
    ): OsCallFailure {
        val cause = if (errno == FsErrno.ENOTDIR.number) IoCause.NotFound else causeOfErrno(errno, ::linuxErrnoValue)
        return OsCallFailure(cause, about, reason(errno))
    }

    private fun reason(errno: Int): String {
        val message = strerror.invokeWithArguments(errno) as MemorySegment
        return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
    }

    companion object {
        /** The calls, made once, or null off Linux or where the JVM refuses native access. */
        val here: FfmFiles? by lazy {
            if (currentLinuxFfmProblem != null) return@lazy null
            try {
                FfmFiles()
            } catch (_: Exception) {
                null
            } catch (_: LinkageError) {
                null
            }
        }
    }
}

/** What [FfmFiles.openAt] answered. */
internal sealed interface Opened {
    data class Fd(val fd: Int) : Opened

    data class Failed(val errno: Int) : Opened
}

/** The bytes a path is named by, as java.nio encodes it, so both name the same file. */
private val pathCharset: Charset by lazy { fileNameEncoding ?: Charsets.UTF_8 }

/** `AT_FDCWD`, which makes [FfmFiles.openAt] take its name as a path. */
internal const val AT_FDCWD = -100

/** A source reading straight from [fd], open on [path], whose info is read from the open file itself. */
private class DescriptorSource(
    private val calls: FfmFiles,
    private val fd: Int,
    private val path: Path,
) : FileSource {
    private var closed = false

    override fun info(): FileInfo = calls.infoOf(fd, path)

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        if (byteCount == 0L) return 0L
        return calls.read(fd, sink, byteCount, path)
    }

    override fun close() {
        if (closed) return
        closed = true
        calls.close(fd)
    }
}

private fun MemorySegment.toFileInfo(): FileInfo {
    val mode = get(JAVA_SHORT, STATX_MODE).toInt() and 0xffff
    val uid = get(JAVA_INT, STATX_UID)
    return FileInfo(
        type = fileTypeOfMode(mode),
        size = get(JAVA_LONG, STATX_SIZE),
        modifiedAt = timestampAt(STATX_MTIME),
        changedAt = timestampAt(STATX_CTIME),
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = effectiveUserId?.let { it == uid },
        links = get(JAVA_INT, STATX_NLINK),
    )
}

private fun MemorySegment.timestampAt(offset: Long): Instant =
    Instant.fromEpochSeconds(get(JAVA_LONG, offset), get(JAVA_INT, offset + TIMESTAMP_NANOS))
