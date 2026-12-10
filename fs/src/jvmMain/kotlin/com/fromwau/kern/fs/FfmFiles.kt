package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.nativeUnavailableHere
import com.fromwau.kern.host.effectiveUserId
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import java.nio.charset.Charset
import kotlin.time.Instant
import kotlinx.io.files.Path

/** The `AT_*` flags of the `*at` calls fs makes, by Linux's numbers. */
private enum class AtFlag(val bit: Int) {
    SYMLINK_NOFOLLOW(0x100),
    REMOVEDIR(0x200),
    EMPTY_PATH(0x1000),
}

private const val STATX_BASIC_STATS = 0x7ff

// struct dirent's name, the same in glibc and musl on every 64-bit Linux CPU.
private const val DIRENT_NAME = 19L

// struct statx, the same on every Linux CPU.
private const val STATX_BYTES = 256L
private const val TIMESTAMP_NANOS = 8L

/** The fields of `struct statx` fs reads, by their byte offsets. */
private enum class StatxField(val offset: Long) {
    NLINK(16L),
    UID(20L),
    MODE(28L),
    SIZE(40L),
    CTIME(96L),
    MTIME(112L),
}

/** The libc calls fs makes itself on Linux, each capturing errno. */
internal class FfmFiles private constructor() {
    private val errnoState = CapturedErrno.OPTION

    private val openat = libcHandle(
        "openat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(3),
    )
    private val statx = libcHandle(
        "statx",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val fcntl = libcHandle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(2),
    )
    private val readCall = libcHandle(
        "read",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val renameCall = libcHandle("rename", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), errnoState)
    private val strerror = libcHandle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))
    private val closeCall = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    private val opendirCall = libcHandle("opendir", FunctionDescriptor.of(ADDRESS, ADDRESS), errnoState)
    private val fdopendirCall = libcHandle("fdopendir", FunctionDescriptor.of(ADDRESS, JAVA_INT), errnoState)
    private val readdirCall = libcHandle("readdir", FunctionDescriptor.of(ADDRESS, ADDRESS), errnoState)
    private val closedirCall = libcHandle("closedir", FunctionDescriptor.of(JAVA_INT, ADDRESS))
    private val unlinkatCall = libcHandle(
        "unlinkat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val errnoLocation = libcHandle("__errno_location", FunctionDescriptor.of(ADDRESS))
    private val listxattr = libcHandle(
        "listxattr",
        FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val getxattr = libcHandle("getxattr", FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG))
    private val setxattr = libcHandle(
        "setxattr",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, JAVA_INT),
    )
    private val removexattr = libcHandle("removexattr", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))

    private fun MemorySegment.errno(): Int = CapturedErrno.of(this)

    /** [name] opened in the folder open as [folder], or at [name] itself for [AT_FDCWD]: the descriptor, or errno. */
    fun openAt(
        folder: Int,
        name: String,
        flags: Int,
    ): Opened<Int> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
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
        val state = CapturedErrno.allocate(arena)
        val old = arena.allocateFrom(from.toString(), pathCharset)
        val new = arena.allocateFrom(to.toString(), pathCharset)
        if (renameCall.invokeWithArguments(state, old, new) as Int == 0) null else failure(state.errno(), from)
    }

    fun close(fd: Int) {
        val _ = closeCall.invokeWithArguments(fd) as Int
    }

    /** The extended attributes of the file at [path], through the xattr calls. */
    fun attributesOf(path: Path): AttributeStore = XattrStore(path.toString())

    private inner class XattrStore(private val path: String) : AttributeStore {
        override fun names(): List<String>? = Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)
            val file = arena.allocateFrom(path, pathCharset)
            val size = listxattr.invokeWithArguments(state, file, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return if (state.errno() == Errno.ENOTSUP.linux) emptyList() else null
            if (size == 0L) return emptyList()
            val names = arena.allocate(size)
            val read = listxattr.invokeWithArguments(state, file, names, size) as Long
            if (read < 0L) return null
            names
                .asSlice(0, read)
                .toArray(JAVA_BYTE)
                .decodeToString()
                .split('\u0000')
                .filter { it.isNotEmpty() }
        }

        override fun value(name: String): ByteArray? = Arena.ofConfined().use { arena ->
            val file = arena.allocateFrom(path, pathCharset)
            val key = arena.allocateFrom(name)
            val size = getxattr.invokeWithArguments(file, key, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return null
            if (size == 0L) return ByteArray(0)
            val value = arena.allocate(size)
            val read = getxattr.invokeWithArguments(file, key, value, size) as Long
            if (read < 0L) null else value.asSlice(0, read).toArray(JAVA_BYTE)
        }

        override fun set(
            name: String,
            value: ByteArray,
        ): Boolean = Arena.ofConfined().use { arena ->
            val bytes = arena.allocate(value.size.coerceAtLeast(1).toLong()).copyFrom(MemorySegment.ofArray(value))
            val file = arena.allocateFrom(path, pathCharset)
            setxattr.invokeWithArguments(file, arena.allocateFrom(name), bytes, value.size.toLong(), 0) as Int == 0
        }

        override fun remove(name: String): Boolean = Arena.ofConfined().use { arena ->
            removexattr.invokeWithArguments(arena.allocateFrom(path, pathCharset), arena.allocateFrom(name)) as Int == 0
        }
    }

    /** The folder at [path] opened for reading, a link at it followed, or throws why not. */
    fun openFolderStream(path: Path): MemorySegment = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val stream = opendirCall.invokeWithArguments(state, arena.allocateFrom(path.toString(), pathCharset))
        if (stream as MemorySegment == MemorySegment.NULL) throw failure(state.errno(), path)
        stream
    }

    /** The folder open as [fd] as a stream to read, which takes [fd] over, or throws why not. */
    fun folderStreamOf(
        fd: Int,
        about: Path,
    ): MemorySegment = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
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
        val state = CapturedErrno.allocate(arena)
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
    ): List<String> = folderNames(read = { read(stream) }, failure = { failure(it, about) })

    /** Removes [name] itself in the folder open as [folder], an empty folder when [isFolder], or throws why not. */
    fun removeAt(
        folder: Int,
        name: String,
        isFolder: Boolean,
        about: Path,
    ) = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val flags = if (isFolder) AtFlag.REMOVEDIR.bit else 0
        val done = unlinkatCall.invokeWithArguments(state, folder, arena.allocateFrom(name, pathCharset), flags) as Int
        if (done != 0) throw failure(state.errno(), about)
    }

    /** What is at [name] in the folder open as [folder], a link there described as the link, or throws why not. */
    fun ownInfoAt(
        folder: Int,
        name: String,
        about: Path,
    ): FileInfo = statxOrThrow(folder, name, AtFlag.SYMLINK_NOFOLLOW.bit, about)

    /** What is at [path], a link followed only when [followLinks], or throws why not: NotFound for ENOTDIR too. */
    fun infoAt(
        path: Path,
        followLinks: Boolean,
    ): FileInfo = statxOrThrow(AT_FDCWD, path.toString(), if (followLinks) 0 else AtFlag.SYMLINK_NOFOLLOW.bit, path)

    /** What the file open as [fd] is, or throws why not; [about] names it in that. */
    fun infoOf(
        fd: Int,
        about: Path,
    ): FileInfo = statxOrThrow(fd, "", AtFlag.EMPTY_PATH.bit, about)

    private fun statxOrThrow(
        folder: Int,
        name: String,
        flags: Int,
        about: Path,
    ): FileInfo = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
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
        val fd = openReadable(streams, ReadOpen(path, followLinks))
        return ChunkedSource(
            READ_CHUNK_BYTES,
            readOnce = { chunk, size -> read(fd, chunk, size, path) },
            readInfo = { infoOf(fd, path) },
            onClose = { close(fd) },
        )
    }

    /** One read open of [path] from the working directory, a link at its last name followed when [followLinks]. */
    private inner class ReadOpen(
        private val path: Path,
        private val followLinks: Boolean,
    ) : DescriptorCalls<Int> {
        override fun open(nonBlocking: Boolean): Opened<Int> {
            val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
            val waiting = if (nonBlocking) OpenFlag.NONBLOCK.bit else 0
            return openAt(AT_FDCWD, path.toString(), OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit or noFollow or waiting)
        }

        override fun typeThere(): FileType? = typeOrNull(path, followLinks)

        override fun typeOf(fd: Int): FileType = infoOf(fd, path).type

        override fun unblock(fd: Int): Exception? = unblock(fd, path)

        override fun close(fd: Int) = this@FfmFiles.close(fd)

        override fun failure(errno: Int): Exception = failure(errno, path)
    }

    /** Clears `O_NONBLOCK` on [fd], answering why it could not, or null. */
    private fun unblock(
        fd: Int,
        path: Path,
    ): Exception? = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val status = fcntl.invokeWithArguments(state, fd, FcntlCommand.GETFL.code, 0) as Int
        val blocking = status and OpenFlag.NONBLOCK.bit.inv()
        val cleared = status >= 0 && fcntl.invokeWithArguments(state, fd, FcntlCommand.SETFL.code, blocking) as Int >= 0
        if (cleared) null else failure(state.errno(), path)
    }

    /** Up to [size] bytes from [fd] into the start of [chunk]: how many, 0 at the end; throws why it could not read. */
    fun read(
        fd: Int,
        chunk: ByteArray,
        size: Int,
        path: Path,
    ): Int = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val segment = arena.allocate(size.toLong())
        var count: Long
        do {
            count = readCall.invokeWithArguments(state, fd, segment, segment.byteSize()) as Long
            if (count < 0 && state.errno() != Errno.EINTR.linux) throw failure(state.errno(), path)
        } while (count < 0)
        MemorySegment.copy(segment, JAVA_BYTE, 0L, chunk, 0, count.toInt())
        count.toInt()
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

/** The bytes a path is named by, as java.nio encodes it, so both name the same file. */
private val pathCharset: Charset by lazy { fileNameEncoding ?: Charsets.UTF_8 }

private fun MemorySegment.toFileInfo(): FileInfo {
    val mode = get(JAVA_SHORT, StatxField.MODE.offset).toInt() and 0xffff
    val uid = get(JAVA_INT, StatxField.UID.offset).toUInt().toLong()
    return FileInfo(
        type = fileTypeOfMode(mode),
        size = get(JAVA_LONG, StatxField.SIZE.offset),
        modifiedAt = timestampAt(StatxField.MTIME.offset),
        changedAt = timestampAt(StatxField.CTIME.offset),
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = effectiveUserId?.let { it == uid },
        links = get(JAVA_INT, StatxField.NLINK.offset),
    )
}

private fun MemorySegment.timestampAt(offset: Long): Instant =
    Instant.fromEpochSeconds(get(JAVA_LONG, offset), get(JAVA_INT, offset + TIMESTAMP_NANOS))
