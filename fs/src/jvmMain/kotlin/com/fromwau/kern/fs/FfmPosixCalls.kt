package com.fromwau.kern.fs

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.FcntlCommand
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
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

/** [PosixCalls] through `java.lang.foreign`: what 64-bit Linux and macOS declare alike, by each one's own numbers. */
internal abstract class FfmPosixCalls : PosixCalls {
    protected val errnoState: Linker.Option = CapturedErrno.OPTION

    private val openat = libcHandle(
        "openat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(3),
    )
    private val closeCall = libcHandle("close", FunctionDescriptor.of(JAVA_INT, JAVA_INT), errnoState)
    private val readlinkat = libcHandle(
        "readlinkat",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val mkdirat = libcHandle(
        "mkdirat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val unlinkat = libcHandle(
        "unlinkat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val renameat = libcHandle(
        "renameat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val symlinkat = libcHandle(
        "symlinkat",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val read = libcHandle(
        "read",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val pread = libcHandle(
        "pread",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG, JAVA_LONG),
        errnoState,
    )
    private val write = libcHandle(
        "write",
        FunctionDescriptor.of(JAVA_LONG, JAVA_INT, ADDRESS, JAVA_LONG),
        errnoState,
    )
    private val ftruncate = libcHandle(
        "ftruncate",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG),
        errnoState,
    )
    private val fsync = libcHandle(
        "fsync",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT),
        errnoState,
    )
    private val fchmod = libcHandle(
        "fchmod",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
    )
    private val futimens = libcHandle(
        "futimens",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val fchown = libcHandle(
        "fchown",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
    )
    private val fchownat = libcHandle(
        "fchownat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
    )
    private val faccessat = libcHandle(
        "faccessat",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT),
        errnoState,
    )
    private val fcntl = libcHandle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT),
        errnoState,
        Linker.Option.firstVariadicArg(2),
    )
    private val fcntlInto = libcHandle(
        "fcntl",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
        Linker.Option.firstVariadicArg(2),
    )
    private val strerror = libcHandle("strerror", FunctionDescriptor.of(ADDRESS, JAVA_INT))

    /** `AT_REMOVEDIR` by this system's number. */
    protected abstract val removeFolderFlag: Int

    /** `AT_SYMLINK_NOFOLLOW` by this system's number. */
    protected abstract val noFollowFlag: Int

    /** `AT_EACCESS` by this system's number. */
    protected abstract val effectiveUserFlag: Int

    /** `UTIME_OMIT`, the nanoseconds that tell `futimens` to leave a time as it is. */
    protected abstract val omitTime: Long

    protected abstract val lockLayout: LockLayout

    final override val workingDirectory: Int = AT_FDCWD

    final override val noFollow: Int = OpenFlag.NOFOLLOW.bit

    final override val listOpen: Int = FOLDER_OPEN

    final override val openFlags = PosixOpenFlags(
        writeOnly = OpenFlag.WRONLY.bit,
        readWrite = OpenFlag.RDWR.bit,
        create = OpenFlag.CREAT.bit,
        exclusive = OpenFlag.EXCL.bit,
        append = OpenFlag.APPEND.bit,
        nonBlocking = OpenFlag.NONBLOCK.bit,
        closeOnExec = OpenFlag.CLOEXEC.bit,
    )

    final override fun openAt(
        folder: Int,
        name: OsString,
        flags: Int,
        mode: Int,
    ): Int = retried { state, arena ->
        openat.invokeWithArguments(state, folder, cString(arena, name.encodedBytes()), flags, mode) as Int
    }

    final override fun tryClose(descriptor: Int): Int =
        answered { state, _ -> closeCall.invokeWithArguments(state, descriptor) as Int }

    final override fun read(
        descriptor: Int,
        into: ByteArray,
        size: Int,
        from: Long?,
    ): Int = Arena.ofConfined().use { arena ->
        val buffer = arena.allocate(size.toLong())
        val count = retried { state, _ ->
            val read = if (from == null) {
                read.invokeWithArguments(state, descriptor, buffer, buffer.byteSize())
            } else {
                pread.invokeWithArguments(state, descriptor, buffer, buffer.byteSize(), from)
            }
            (read as Long).toInt()
        }
        if (count > 0) MemorySegment.copy(buffer, JAVA_BYTE, 0L, into, 0, count)
        count
    }

    final override fun write(
        descriptor: Int,
        bytes: ByteArray,
        offset: Int,
        size: Int,
    ): Int = Arena.ofConfined().use { arena ->
        // No more than this is held outside the heap at once; the caller writes what is left after it.
        val buffer = arena.allocate(minOf(size, WRITE_BYTES).toLong())
        MemorySegment.copy(bytes, offset, buffer, JAVA_BYTE, 0L, buffer.byteSize().toInt())
        retried { state, _ ->
            (write.invokeWithArguments(state, descriptor, buffer, buffer.byteSize()) as Long).toInt()
        }
    }

    final override fun empty(descriptor: Int): Int =
        retried { state, _ -> ftruncate.invokeWithArguments(state, descriptor, 0L) as Int }

    override fun sync(descriptor: Int): Int =
        retried { state, _ -> fsync.invokeWithArguments(state, descriptor) as Int }

    final override fun setPermissions(
        descriptor: Int,
        bits: Int,
    ): Int = retried { state, _ -> fchmod.invokeWithArguments(state, descriptor, bits) as Int }

    final override fun setModifiedTime(
        descriptor: Int,
        time: Instant,
    ): Int = retried { state, arena ->
        // Two struct timespec, each its seconds and its nanoseconds: the access time, then the modification time.
        val times = arena.allocate(JAVA_LONG, 4L)
        times.setAtIndex(JAVA_LONG, 1L, omitTime)
        times.setAtIndex(JAVA_LONG, 2L, time.epochSeconds)
        times.setAtIndex(JAVA_LONG, 3L, time.nanosecondsOfSecond.toLong())
        futimens.invokeWithArguments(state, descriptor, times) as Int
    }

    final override fun changeGroup(
        descriptor: Int,
        group: Int,
    ): Int = retried { state, _ -> fchown.invokeWithArguments(state, descriptor, UNCHANGED_OWNER, group) as Int }

    final override fun changeGroupAt(
        folder: Int,
        name: OsString,
        group: Int,
    ): Int = answered { state, arena ->
        val file = cString(arena, name.encodedBytes())
        fchownat.invokeWithArguments(state, folder, file, UNCHANGED_OWNER, group, noFollowFlag) as Int
    }

    final override fun mayWriteAt(
        folder: Int,
        name: OsString,
    ): Int = answered { state, arena ->
        faccessat.invokeWithArguments(state, folder, cString(arena, name.encodedBytes()), W_OK, effectiveUserFlag) as Int
    }

    final override fun makeWaiting(descriptor: Int): Int {
        val status = fcntl(descriptor, FcntlCommand.GETFL.code, 0)
        if (status < 0) return status
        return fcntl(descriptor, FcntlCommand.SETFL.code, status and OpenFlag.NONBLOCK.bit.inv())
    }

    final override fun copyFrom(
        descriptor: Int,
        least: Int,
    ): Int = fcntl(descriptor, FcntlCommand.DUPFD_CLOEXEC.code, least)

    /** `fcntl` of [command] with a number, made again after EINTR. */
    protected fun fcntl(
        descriptor: Int,
        command: Int,
        argument: Int,
    ): Int = retried { state, _ -> fcntl.invokeWithArguments(state, descriptor, command, argument) as Int }

    /** `fcntl` of [command] with a place in memory, made again after EINTR. */
    protected fun fcntl(
        descriptor: Int,
        command: Int,
        place: MemorySegment,
    ): Int = retried { state, _ -> fcntlInto.invokeWithArguments(state, descriptor, command, place) as Int }

    final override fun tryLock(descriptor: Int): Int =
        Arena.ofConfined().use { arena -> fcntl(descriptor, FcntlCommand.SETLK.code, lockLayout.wholeFile(arena)) }

    final override fun lockHolder(descriptor: Int): Long? = Arena.ofConfined().use { arena ->
        val asked = lockLayout.wholeFile(arena)
        val answer = fcntl(descriptor, FcntlCommand.GETLK.code, asked)
        // Let go of between the attempt and the question.
        if (answer < 0 || lockLayout.isUnlocked(asked)) null else lockHolderOrNull(lockLayout.pidOf(asked))
    }

    final override fun readLinkAt(
        folder: Int,
        name: OsString,
        room: Int,
    ): Answer<ByteArray> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val buffer = arena.allocate(room.toLong())
        val link = cString(arena, name.encodedBytes())
        val length = readlinkat.invokeWithArguments(state, folder, link, buffer, buffer.byteSize()) as Long
        if (length < 0L) {
            Answer.Failed(CapturedErrno.of(state))
        } else {
            Answer.Given(buffer.asSlice(0, length).toArray(JAVA_BYTE))
        }
    }

    final override fun makeFolderAt(
        folder: Int,
        name: OsString,
        mode: Int,
    ): Int = answered { state, arena ->
        mkdirat.invokeWithArguments(state, folder, cString(arena, name.encodedBytes()), mode) as Int
    }

    final override fun removeAt(
        folder: Int,
        name: OsString,
        isFolder: Boolean,
    ): Int = answered { state, arena ->
        val flags = if (isFolder) removeFolderFlag else 0
        unlinkat.invokeWithArguments(state, folder, cString(arena, name.encodedBytes()), flags) as Int
    }

    final override fun renameAt(
        fromFolder: Int,
        from: OsString,
        toFolder: Int,
        to: OsString,
    ): Int = answered { state, arena ->
        val old = cString(arena, from.encodedBytes())
        val new = cString(arena, to.encodedBytes())
        renameat.invokeWithArguments(state, fromFolder, old, toFolder, new) as Int
    }

    final override fun symlinkAt(
        target: OsString,
        folder: Int,
        name: OsString,
    ): Int = answered { state, arena ->
        val held = cString(arena, target.encodedBytes())
        symlinkat.invokeWithArguments(state, held, folder, cString(arena, name.encodedBytes())) as Int
    }

    /** What [call] answers, given where it leaves errno, or that errno negated where it answers -1. */
    protected inline fun answered(call: (state: MemorySegment, arena: Arena) -> Int): Int =
        Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)
            val answer = call(state, arena)
            if (answer == -1) -CapturedErrno.of(state) else answer
        }

    /** [answered], made again after EINTR. */
    protected inline fun retried(call: (state: MemorySegment, arena: Arena) -> Int): Int {
        while (true) {
            val answer = answered(call)
            if (answer != interrupted) return answer
        }
    }

    final override fun reason(errno: Int): String {
        val message = strerror.invokeWithArguments(errno) as MemorySegment
        return if (message == MemorySegment.NULL) "errno $errno" else message.reinterpret(Long.MAX_VALUE).getString(0)
    }
}

/** What a call cut short by a signal answers here. */
internal val interrupted: Int = -checkNotNull(Errno.EINTR.valueHere())

private const val W_OK = 2

/** The id `fchown` takes as "leave this one as it is". */
private const val UNCHANGED_OWNER = -1

/** How much one write hands over at most. */
private const val WRITE_BYTES = 1 shl 16

/** Where a system's `struct flock` holds what fs asks for and reads, by byte offsets, and its number for a write lock. */
internal class LockLayout(
    private val bytes: Long,
    private val type: Long,
    private val pid: Long,
    private val writeLock: Short,
) {
    /** The request for a write lock on a whole file: from its start, which 0 is, and to its end, as a length of 0 says. */
    fun wholeFile(arena: Arena): MemorySegment =
        arena.allocate(bytes, Long.SIZE_BYTES.toLong()).apply { set(JAVA_SHORT, type, writeLock) }

    fun isUnlocked(answer: MemorySegment): Boolean = answer.get(JAVA_SHORT, type) == F_UNLCK

    fun pidOf(answer: MemorySegment): Int = answer.get(JAVA_INT, pid)
}

/** The same number on Linux and macOS. */
private const val F_UNLCK: Short = 2
