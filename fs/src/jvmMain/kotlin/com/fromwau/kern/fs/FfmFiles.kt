package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.nativeUnavailableHere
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

private const val AT_EMPTY_PATH = 0x1000
private const val AT_SYMLINK_NOFOLLOW = 0x100
private const val STATX_BASIC_STATS = 0x7ff
private const val F_GETFL = 3
private const val F_SETFL = 4
private const val READ_CHUNK_BYTES = 8192L
private const val AT_REMOVEDIR = 0x200

// struct dirent's name, the same in glibc and musl on every 64-bit Linux CPU.
private const val DIRENT_NAME = 19L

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
    private val renameCall = handle("rename", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), errnoState)
    private val strerror = handle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))
    private val closeCall = handle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val opendirCall = handle("opendir", FunctionDescriptor.of(ADDRESS, ADDRESS), errnoState)
    private val fdopendirCall = handle("fdopendir", FunctionDescriptor.of(ADDRESS, JAVA_INT), errnoState)
    private val readdirCall = handle("readdir", FunctionDescriptor.of(ADDRESS, ADDRESS), errnoState)
    private val closedirCall = handle("closedir", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    private val unlinkatCall = handle(
        "unlinkat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val errnoLocation = handle("__errno_location", FunctionDescriptor.of(ADDRESS))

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
        } while (fd < 0 && state.errno() == Errno.EINTR.linux)
        if (fd >= 0) Opened.Fd(fd) else Opened.Failed(state.errno())
    }

    /** Renames [from] to [to], replacing a file there: null once done, else why not. */
    fun rename(
        from: Path,
        to: Path,
    ): OsCallFailure? = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val old = arena.allocateFrom(from.toString(), pathCharset)
        val new = arena.allocateFrom(to.toString(), pathCharset)
        if (renameCall.invokeWithArguments(state, old, new) as Int == 0) null else failure(state.errno(), from)
    }

    fun close(fd: Int) {
        val _ = closeCall.invokeWithArguments(fd) as Int
    }

    /** The folder at [path] opened for reading, a link at it followed, or throws why not. */
    fun openFolderStream(path: Path): MemorySegment = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val stream = opendirCall.invokeWithArguments(state, arena.allocateFrom(path.toString(), pathCharset))
        if (stream as MemorySegment == MemorySegment.NULL) throw failure(state.errno(), path)
        stream
    }

    /** The folder open as [fd] as a stream to read, which takes [fd] over, or throws why not. */
    fun folderStreamOf(
        fd: Int,
        about: Path,
    ): MemorySegment = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val stream = fdopendirCall.invokeWithArguments(state, fd) as MemorySegment
        if (stream == MemorySegment.NULL) throw failure(state.errno(), about)
        stream
    }

    /** Closes a folder stream, and the descriptor it was made from. */
    fun closeFolderStream(stream: MemorySegment) {
        val _ = closedirCall.invokeWithArguments(stream) as Int
    }

    /** The next entry [stream] reads. */
    fun readEntry(stream: MemorySegment): FolderRead = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        // readdir answers null both at the end and on a failure, which only errno tells apart, and leaves it as it
        // was at the end.
        (errnoLocation.invokeWithArguments() as MemorySegment).reinterpret(Int.SIZE_BYTES.toLong()).set(JAVA_INT, 0, 0)
        val entry = readdirCall.invokeWithArguments(state, stream) as MemorySegment
        when {
            entry != MemorySegment.NULL ->
                FolderRead.Entry(entry.reinterpret(Long.MAX_VALUE).getString(DIRENT_NAME, pathCharset))
            state.errno() != 0 -> FolderRead.Failed(state.errno())
            else -> FolderRead.End
        }
    }

    /**
     * The names [stream] reads, `.` and `..` left out, each read by [read]; throws why a read failed, [about] naming
     * the folder.
     */
    fun readNames(
        stream: MemorySegment,
        about: Path,
        read: (MemorySegment) -> FolderRead = ::readEntry,
    ): List<String> {
        val names = mutableListOf<String>()
        while (true) {
            when (val next = read(stream)) {
                is FolderRead.Entry -> if (next.name != "." && next.name != "..") names += next.name
                FolderRead.End -> return names
                is FolderRead.Failed -> throw failure(next.errno, about)
            }
        }
    }

    /** Removes [name] itself in the folder open as [folder], an empty folder when [isFolder], or throws why not. */
    fun removeAt(
        folder: Int,
        name: String,
        isFolder: Boolean,
        about: Path,
    ) = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val flags = if (isFolder) AT_REMOVEDIR else 0
        val done = unlinkatCall.invokeWithArguments(state, folder, arena.allocateFrom(name, pathCharset), flags) as Int
        if (done != 0) throw failure(state.errno(), about)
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
        // An open that may not wait answers EWOULDBLOCK for a regular file another open holds a lease on.
        val leased = { opened: Opened ->
            opened is Opened.Failed && opened.errno == Errno.EAGAIN.linux &&
                typeThere(path, followLinks) == FileType.Regular
        }
        val fd = when (val opened = waitingOutLeases(leased) { openAt(AT_FDCWD, path.toString(), flags) }) {
            is Opened.Fd -> opened.fd
            is Opened.Failed -> {
                // An open for a device with nothing behind it, such as the terminal of a process that has none.
                if (opened.errno == Errno.ENXIO.linux) {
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
            if (count < 0 && state.errno() != Errno.EINTR.linux) throw failure(state.errno(), path)
        } while (count < 0)
        if (count == 0L) return -1L
        sink.write(chunk.asSlice(0, count).toArray(java.lang.foreign.ValueLayout.JAVA_BYTE))
        count
    }

    /** [errno] from a call on [about] as the failure fs types by its cause. */
    fun failure(
        errno: Int,
        about: Path,
    ): OsCallFailure {
        return OsCallFailure(SystemCause.ofErrno(errno), about, reason(errno), errno)
    }

    private fun reason(errno: Int): String {
        val message = strerror.invokeWithArguments(errno) as MemorySegment
        return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
    }

    companion object {
        private val made: Made by lazy { make() }

        /** The calls, made once, or null where kern cannot reach the C library, as [unavailable] says why. */
        val here: FfmFiles? get() = (made as? Made.Calls)?.calls

        /** Why there are no calls here, or null where there are. */
        val unavailable: NativeUnavailable? get() = (made as? Made.Refused)?.why

        /** The calls, or throws [NativeUnavailableFailure] for why there are none. */
        fun calls(): FfmFiles = when (val made = made) {
            is Made.Calls -> made.calls
            is Made.Refused -> throw NativeUnavailableFailure(made.why)
        }

        private fun make(): Made {
            nativeUnavailableHere?.let { return Made.Refused(it) }
            return try {
                Made.Calls(FfmFiles())
            } catch (_: NoSuchElementException) {
                // A symbol this C library lacks, as statx before glibc 2.28.
                Made.Refused(NativeUnavailable.OldLibc)
            } catch (_: Exception) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            } catch (_: LinkageError) {
                Made.Refused(NativeUnavailable.NativeAccessDenied)
            }
        }
    }

    private sealed interface Made {
        class Calls(val calls: FfmFiles) : Made

        class Refused(val why: NativeUnavailable) : Made
    }
}

/** What one read of a folder stream gave. */
internal sealed interface FolderRead {
    data class Entry(val name: String) : FolderRead

    data object End : FolderRead

    data class Failed(val errno: Int) : FolderRead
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
