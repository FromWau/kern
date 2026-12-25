package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.currentLinuxCpu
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
import kotlin.time.Instant
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes

/** The `AT_*` flags of the `*at` calls fs makes, by Linux's numbers. */
private enum class AtFlag(val bit: Int) {
    SYMLINK_NOFOLLOW(0x100),
    REMOVEDIR(0x200),
    EMPTY_PATH(0x1000),
}

private const val STATX_BASIC_STATS = 0x7ff

/** The Linux system calls fs makes through `syscall`, by their numbers on each CPU. */
private enum class LinuxSyscall(val x86: Long, val arm: Long) {
    // glibc wraps getdents64 only from 2.30, and kern's JVM floor is 2.28.
    GETDENTS64(217L, 61L),

    // glibc wraps renameat2 from 2.28, and musl does not.
    RENAMEAT2(316L, 276L),
    ;

    val number: Long get() = if (currentLinuxCpu == LinuxCpu.Aarch64) arm else x86
}

private const val RENAME_NOREPLACE = 1L

// struct flock on 64-bit Linux: l_type, l_whence, then l_start and l_len as 0 for the whole file, and l_pid.
private const val FLOCK_BYTES = 32L
private const val FLOCK_PID = 24L
private const val F_WRLCK: Short = 1
private const val F_UNLCK: Short = 2

// struct statx, the same on every Linux CPU.
private const val STATX_BYTES = 256L
private const val TIMESTAMP_NANOS = 8L

/** The fields of `struct statx` fs reads, by their byte offsets. */
private enum class StatxField(val offset: Long) {
    NLINK(16L),
    UID(20L),
    MODE(28L),
    INO(32L),
    SIZE(40L),
    CTIME(96L),
    MTIME(112L),
    DEV_MAJOR(136L),
    DEV_MINOR(140L),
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
    private val fcntlLock = libcHandle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
        Linker.Option.firstVariadicArg(2),
    )
    private val readCall = libcHandle(
        "read",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val renameCall = libcHandle("rename", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), errnoState)
    private val symlinkCall = libcHandle("symlink", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS), errnoState)
    private val readlinkat = libcHandle(
        "readlinkat",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val strerror = libcHandle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))
    private val closeCall = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT))
    // syscall reads each argument after the number as a long.
    private val getdents64 = libcHandle(
        "syscall",
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG),
        errnoState,
        Linker.Option.firstVariadicArg(1),
    )
    private val renameat2 = libcHandle(
        "syscall",
        FunctionDescriptor.of(JAVA_LONG, JAVA_LONG, JAVA_LONG, ADDRESS, JAVA_LONG, ADDRESS, JAVA_LONG),
        errnoState,
        Linker.Option.firstVariadicArg(1),
    )
    private val unlinkatCall = libcHandle(
        "unlinkat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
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

    /**
     * [name] opened in the folder open as [folder], or at [name] itself for [AT_FDCWD], a file the open makes getting
     * [mode]: the descriptor, or errno.
     */
    fun openAt(
        folder: Int,
        name: ByteArray,
        flags: Int,
        mode: Int = 0,
    ): Opened<Int> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val path = cString(arena, name)
        val fd = retryingInterrupted({ state.errno() }) {
            (openat.invokeWithArguments(state, folder, path, flags, mode) as Int).toLong()
        }.toInt()
        if (fd >= 0) Opened.Fd(fd) else Opened.Failed(state.errno())
    }

    /** Renames [from] to [to], replacing a file there: null once done, else why not. */
    fun rename(
        from: Path,
        to: Path,
    ): OsCallFailure? = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val old = cString(arena, from.encodedBytes())
        val new = cString(arena, to.encodedBytes())
        if (renameCall.invokeWithArguments(state, old, new) as Int == 0) null else failure(state.errno(), from)
    }

    /** Renames [from] to [to] in one step that refuses anything at [to]. */
    fun renameNoReplace(
        from: Path,
        to: Path,
    ): NoReplaceRename = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val number = LinuxSyscall.RENAMEAT2.number
        val here = AT_FDCWD.toLong()
        val old = cString(arena, from.encodedBytes())
        val new = cString(arena, to.encodedBytes())
        val done = renameat2.invokeWithArguments(state, number, here, old, here, new, RENAME_NOREPLACE) as Long
        if (done == 0L) return NoReplaceRename.Renamed
        val errno = state.errno()
        noReplaceFailure(errno) { failure(errno, from) }
    }

    /**
     * The process that holds the lock on the file at [path], a link there followed only with [followLinks], or null
     * where none is named or the file is not the one [key] tells. It opens and closes the file, which drops every lock
     * this process has on it.
     */
    fun lockHolder(
        path: Path,
        key: FileKey,
        followLinks: Boolean,
    ): Long? {
        val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
        val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit or OpenFlag.NONBLOCK.bit or noFollow
        val fd = (openAt(AT_FDCWD, path.encodedBytes(), flags) as? Opened.Fd ?: return null).fd
        return try {
            if (keyOf(fd, path) == key) lockHolder(fd) else null
        } catch (_: OsCallFailure) {
            null
        } finally {
            close(fd)
        }
    }

    private fun lockHolder(fd: Int): Long? = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val asked = arena.allocate(FLOCK_BYTES, Long.SIZE_BYTES.toLong())
        asked.set(JAVA_SHORT, 0L, F_WRLCK)
        val answer = retryingInterrupted({ state.errno() }) {
            (fcntlLock.invokeWithArguments(state, fd, FcntlCommand.GETLK.code, asked) as Int).toLong()
        }
        // Let go of between the attempt and the question.
        if (answer == -1L || asked.get(JAVA_SHORT, 0L) == F_UNLCK) return null
        lockHolderOrNull(asked.get(JAVA_INT, FLOCK_PID))
    }

    /** Makes [path] a symlink holding [target]'s bytes as given, a trailing slash too: null once made, else why not. */
    fun symlink(
        path: Path,
        target: Path,
    ): OsCallFailure? = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val held = cString(arena, target.encodedBytes())
        val link = cString(arena, path.encodedBytes())
        if (symlinkCall.invokeWithArguments(state, held, link) as Int == 0) null else failure(state.errno(), path)
    }

    /** What the symlink [path] holds, as written, or throws why it cannot be read. */
    fun readLinkTarget(
        path: Path,
        bufferBytes: Int = PATH_MAX_BYTES,
    ): OsString = readLinkAt(AT_FDCWD, path.encodedBytes(), about = path, bufferBytes)

    /** What the symlink [name] in the folder open as [folder] holds, as written, or throws why it cannot be read. */
    fun readLinkAt(
        folder: Int,
        name: ByteArray,
        about: Path,
        bufferBytes: Int = PATH_MAX_BYTES,
    ): OsString = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val buffer = arena.allocate(bufferBytes.toLong())
        val link = cString(arena, name)
        val length = readlinkat.invokeWithArguments(state, folder, link, buffer, buffer.byteSize()) as Long
        if (length < 0L) throw failure(state.errno(), about)
        // The target comes without a terminating NUL, and one that fills the buffer may have been cut short.
        if (length >= bufferBytes) {
            throw OsCallFailure(SystemCause.Other, about, "link target longer than $bufferBytes bytes")
        }
        OsString.fromSystemBytes(buffer.asSlice(0, length).toArray(JAVA_BYTE))
    }

    fun close(fd: Int) {
        val _ = closeCall.invokeWithArguments(fd) as Int
    }

    /** The extended attributes of the file at [path], through the xattr calls. */
    fun attributesOf(path: Path): AttributeStore = XattrStore(path.encodedBytes())

    private inner class XattrStore(private val path: ByteArray) : AttributeStore {
        override fun names(): List<OsString>? = Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)
            val file = cString(arena, path)
            val size = listxattr.invokeWithArguments(state, file, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return if (state.errno() == Errno.ENOTSUP.linux) emptyList() else null
            if (size == 0L) return emptyList()
            val names = arena.allocate(size)
            val read = listxattr.invokeWithArguments(state, file, names, size) as Long
            if (read < 0L) return null
            names
                .asSlice(0, read)
                .toArray(JAVA_BYTE)
                .attributeNames()
        }

        override fun value(name: OsString): ByteArray? = Arena.ofConfined().use { arena ->
            val file = cString(arena, path)
            val key = cString(arena, name.encodedBytes())
            val size = getxattr.invokeWithArguments(file, key, MemorySegment.NULL, 0L) as Long
            if (size < 0L) return null
            if (size == 0L) return ByteArray(0)
            val value = arena.allocate(size)
            val read = getxattr.invokeWithArguments(file, key, value, size) as Long
            if (read < 0L) null else value.asSlice(0, read).toArray(JAVA_BYTE)
        }

        override fun set(
            name: OsString,
            value: ByteArray,
        ): Boolean = Arena.ofConfined().use { arena ->
            val bytes = arena.allocate(value.size.coerceAtLeast(1).toLong()).copyFrom(MemorySegment.ofArray(value))
            val file = cString(arena, path)
            val key = cString(arena, name.encodedBytes())
            setxattr.invokeWithArguments(file, key, bytes, value.size.toLong(), 0) as Int == 0
        }

        override fun remove(name: OsString): Boolean = Arena.ofConfined().use { arena ->
            removexattr.invokeWithArguments(cString(arena, path), cString(arena, name.encodedBytes())) as Int == 0
        }
    }

    /** The folder at [path] opened for reading, a link at it followed, or throws why not. */
    fun openFolderStream(path: Path): FolderStream {
        val flags = OpenFlag.RDONLY.bit or OpenFlag.DIRECTORY.bit or OpenFlag.CLOEXEC.bit
        return when (val opened = openAt(AT_FDCWD, path.encodedBytes(), flags)) {
            is Opened.Fd -> folderStreamOf(opened.fd)
            is Opened.Failed -> throw failure(opened.errno, path)
        }
    }

    /** The folder open as [fd], read from its descriptor's offset, as a stream that takes [fd] over. */
    fun folderStreamOf(fd: Int): FolderStream {
        val arena = Arena.ofConfined()
        val state = CapturedErrno.allocate(arena)
        val number = LinuxSyscall.GETDENTS64.number
        return FolderStream(
            fd,
            arena,
            fill = { buffer ->
                getdents64.invokeWithArguments(state, number, fd.toLong(), buffer, buffer.byteSize()) as Long
            },
            errno = { state.errno() },
        )
    }

    /** Closes a folder stream and its descriptor. */
    fun closeFolderStream(stream: FolderStream) {
        close(stream.fd)
        stream.close()
    }

    /** The next entry [stream] reads. */
    fun readEntry(stream: FolderStream): FolderRead = stream.read()

    /**
     * The names [stream] reads, `.` and `..` left out, each read by [read]; throws why a read failed, [about] naming
     * the folder.
     */
    fun readNames(
        stream: FolderStream,
        about: Path,
        read: (FolderStream) -> FolderRead = ::readEntry,
    ): List<OsString> = folderNames(read = { read(stream) }, failure = { failure(it, about) })

    /** Removes [name] itself in the folder open as [folder], an empty folder when [isFolder], or throws why not. */
    fun removeAt(
        folder: Int,
        name: ByteArray,
        isFolder: Boolean,
        about: Path,
    ) = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val flags = if (isFolder) AtFlag.REMOVEDIR.bit else 0
        val done = unlinkatCall.invokeWithArguments(state, folder, cString(arena, name), flags) as Int
        if (done != 0) throw failure(state.errno(), about)
    }

    /** What is at [name] in the folder open as [folder], a link there described as the link, or throws why not. */
    fun ownStatusAt(
        folder: Int,
        name: ByteArray,
        about: Path,
    ): EntryStatus = statxOrThrow(folder, name, AtFlag.SYMLINK_NOFOLLOW.bit, about, MemorySegment::entryStatus)

    /** What [name] in the folder open as [folder] leads to, or throws why not. */
    fun infoThroughAt(
        folder: Int,
        name: ByteArray,
        about: Path,
    ): FileInfo = statxOrThrow(folder, name, 0, about, MemorySegment::toFileInfo)

    /** What the file open as [fd] is and what tells it from any other, or throws why not; [about] names it in that. */
    fun statusOf(
        fd: Int,
        about: Path,
    ): EntryStatus = statxOrThrow(fd, ByteArray(0), AtFlag.EMPTY_PATH.bit, about, MemorySegment::entryStatus)

    /** What is at [path], a link followed only when [followLinks], or throws why not: NotFound for ENOTDIR too. */
    fun infoAt(
        path: Path,
        followLinks: Boolean,
    ): FileInfo {
        val flags = if (followLinks) 0 else AtFlag.SYMLINK_NOFOLLOW.bit
        return statxOrThrow(AT_FDCWD, path.encodedBytes(), flags, path, MemorySegment::toFileInfo)
    }

    /** What the file open as [fd] is, or throws why not; [about] names it in that. */
    fun infoOf(
        fd: Int,
        about: Path,
    ): FileInfo = statxOrThrow(fd, ByteArray(0), AtFlag.EMPTY_PATH.bit, about, MemorySegment::toFileInfo)

    /** What tells the file open as [fd] from any other, or throws why not; [about] names it in that. */
    fun keyOf(
        fd: Int,
        about: Path,
    ): FileKey = statxOrThrow(fd, ByteArray(0), AtFlag.EMPTY_PATH.bit, about, MemorySegment::toFileKey)

    /** Whose the file open as [fd] is, or throws why it could not be told; [about] names it in that. */
    fun ownerOf(
        fd: Int,
        about: Path,
    ): EntryOwner = statxOrThrow(fd, ByteArray(0), AtFlag.EMPTY_PATH.bit, about, MemorySegment::toEntryOwner)

    private fun <T> statxOrThrow(
        folder: Int,
        name: ByteArray,
        flags: Int,
        about: Path,
        read: (MemorySegment) -> T,
    ): T = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val buffer = arena.allocate(STATX_BYTES)
        val path = cString(arena, name)
        val done = statx.invokeWithArguments(state, folder, path, flags, STATX_BASIC_STATS, buffer)
        if (done as Int != 0) throw failure(state.errno(), about)
        read(buffer)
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
    ): FileSource = openSourceAt(AT_FDCWD, path.encodedBytes(), path, followLinks, streams)

    /** [openSource] of [name] in the folder open as [folder]; [path] names the file in a failure. */
    fun openSourceAt(
        folder: Int,
        name: ByteArray,
        path: Path,
        followLinks: Boolean,
        streams: Boolean,
    ): FileSource {
        val fd = openReadable(streams, ReadOpen(folder, name, path, followLinks))
        return ChunkedSource(
            READ_CHUNK_BYTES,
            readOnce = { chunk, size -> read(fd, chunk, size, path) },
            readInfo = { infoOf(fd, path) },
            onClose = { close(fd) },
        )
    }

    /** One read open of [name] in [folder], the file [path], a link at its last name followed when [followLinks]. */
    private inner class ReadOpen(
        private val folder: Int,
        private val name: ByteArray,
        private val path: Path,
        private val followLinks: Boolean,
    ) : DescriptorCalls<Int> {
        override fun open(nonBlocking: Boolean): Opened<Int> {
            val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
            val waiting = if (nonBlocking) OpenFlag.NONBLOCK.bit else 0
            val flags = OpenFlag.RDONLY.bit or OpenFlag.CLOEXEC.bit or noFollow or waiting
            return openAt(folder, name, flags)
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
        val count = retryingInterrupted({ state.errno() }) {
            readCall.invokeWithArguments(state, fd, segment, segment.byteSize()) as Long
        }
        if (count < 0) throw failure(state.errno(), path)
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

    /** The system's own words for [errno]. */
    fun reason(errno: Int): String {
        val message = strerror.invokeWithArguments(errno) as MemorySegment
        return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
    }

    companion object {
        private val made: Made by lazy { make() }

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

/**
 * [call] made again for as long as it answers -1 with EINTR as the [errno] it left, answering what it last answered, as
 * Rust's `cvt_r` does: a signal handler installed without SA_RESTART cuts a waiting call short.
 */
internal inline fun retryingInterrupted(
    errno: () -> Int,
    call: () -> Long,
): Long {
    while (true) {
        val answer = call()
        if (answer != -1L || errno() != Errno.EINTR.linux) return answer
    }
}

private fun MemorySegment.entryStatus(): EntryStatus = EntryStatus(toFileInfo(), toFileKey())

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

private fun MemorySegment.toEntryOwner(): EntryOwner {
    val mode = get(JAVA_SHORT, StatxField.MODE.offset).toInt() and 0xffff
    return EntryOwner(
        type = fileTypeOfMode(mode),
        key = toFileKey(),
        user = get(JAVA_INT, StatxField.UID.offset).toUInt().toLong(),
        mode = mode and PERMISSION_BITS,
    )
}

/** The device and inode in this `struct statx`, the device as glibc's `makedev` joins its numbers into `st_dev`. */
private fun MemorySegment.toFileKey(): FileKey {
    val major = get(JAVA_INT, StatxField.DEV_MAJOR.offset).toUInt().toLong()
    val minor = get(JAVA_INT, StatxField.DEV_MINOR.offset).toUInt().toLong()
    val device = (major and 0xfffff000L shl 32) or (major and 0xfffL shl 8) or
        (minor and 0xffffff00L shl 12) or (minor and 0xffL)
    return FileKey(device, inode = get(JAVA_LONG, StatxField.INO.offset))
}

private fun MemorySegment.timestampAt(offset: Long): Instant =
    Instant.fromEpochSeconds(get(JAVA_LONG, offset), get(JAVA_INT, offset + TIMESTAMP_NANOS))
