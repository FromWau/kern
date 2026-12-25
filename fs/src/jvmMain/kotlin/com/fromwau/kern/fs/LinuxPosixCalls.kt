package com.fromwau.kern.fs

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.LinuxCpu
import com.fromwau.kern.host.currentLinuxCpu
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import kotlin.time.Instant

// The flags of statx and unlinkat, by Linux's numbers.
private const val AT_SYMLINK_NOFOLLOW = 0x100
private const val AT_REMOVEDIR = 0x200
private const val AT_EMPTY_PATH = 0x1000
private const val STATX_BASIC_STATS = 0x7ff

private const val SEEK_SET = 0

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

/**
 * [PosixCalls] on Linux: a status through `statx`, which is one layout on every CPU, and names by `getdents64`,
 * each read by [readEntry].
 */
internal class LinuxPosixCalls(
    private val readEntry: (FolderStream) -> FolderRead = FolderStream::read,
) : FfmPosixCalls() {
    private val statx = libcHandle(
        "statx",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS),
        errnoState,
    )
    private val lseek = libcHandle("lseek", FunctionDescriptor.of(JAVA_LONG, JAVA_INT, JAVA_LONG, JAVA_INT), errnoState)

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

    override val removeFolderFlag: Int = AT_REMOVEDIR

    override val searchOpen: Int = PIN_OPEN

    override val traversalOpen: Int = PIN_OPEN

    override val user: Long? get() = effectiveUserId

    override fun statusOf(descriptor: Int): Answer<PosixStatus> = status(descriptor, OsString(""), AT_EMPTY_PATH)

    override fun statusAt(
        folder: Int,
        name: OsString,
        followLast: Boolean,
    ): Answer<PosixStatus> = status(folder, name, if (followLast) 0 else AT_SYMLINK_NOFOLLOW)

    private fun status(
        folder: Int,
        name: OsString,
        flags: Int,
    ): Answer<PosixStatus> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val info = arena.allocate(STATX_BYTES, Long.SIZE_BYTES.toLong())
        val path = cString(arena, name.encodedBytes())
        val done = statx.invokeWithArguments(state, folder, path, flags, STATX_BASIC_STATS, info) as Int
        if (done == 0) Answer.Given(info.toPosixStatus()) else Answer.Failed(CapturedErrno.of(state))
    }

    override fun renameExclusiveAt(
        folder: Int,
        from: OsString,
        to: OsString,
    ): Int = answered { state, arena ->
        val number = LinuxSyscall.RENAMEAT2.number
        val old = cString(arena, from.encodedBytes())
        val new = cString(arena, to.encodedBytes())
        val here = folder.toLong()
        (renameat2.invokeWithArguments(state, number, here, old, here, new, RENAME_NOREPLACE) as Long).toInt()
    }

    override fun namesIn(descriptor: Int): Answer<List<OsString>> {
        // A listing before this one left the descriptor's offset at the end.
        val rewound = answered { state, _ ->
            (lseek.invokeWithArguments(state, descriptor, 0L, SEEK_SET) as Long).toInt()
        }
        if (rewound < 0) return Answer.Failed(-rewound)
        return folderStreamOf(descriptor).use { stream -> folderNames { readEntry(stream) } }
    }

    /** The folder open as [descriptor], read from its offset. */
    private fun folderStreamOf(descriptor: Int): FolderStream {
        val arena = Arena.ofConfined()
        val state = CapturedErrno.allocate(arena)
        val number = LinuxSyscall.GETDENTS64.number
        return FolderStream(
            descriptor,
            arena,
            fill = { buffer ->
                getdents64.invokeWithArguments(state, number, descriptor.toLong(), buffer, buffer.byteSize()) as Long
            },
            errno = { CapturedErrno.of(state) },
        )
    }

    override fun placeOf(descriptor: Int): Path? {
        val link = OsString("/proc/self/fd/$descriptor")
        val target = readLinkAt(workingDirectory, link, PATH_MAX_BYTES).orNull() ?: return null
        if (target.size >= PATH_MAX_BYTES) return null
        return Path(OsString.fromSystemBytes(target)).takeIf { it.isAbsolute }
    }
}

private fun MemorySegment.toPosixStatus(): PosixStatus = PosixStatus(
    key = toFileKey(),
    mode = get(JAVA_SHORT, StatxField.MODE.offset).toInt() and 0xffff,
    links = get(JAVA_INT, StatxField.NLINK.offset),
    user = get(JAVA_INT, StatxField.UID.offset).toUInt().toLong(),
    size = get(JAVA_LONG, StatxField.SIZE.offset),
    modifiedAt = timestampAt(StatxField.MTIME.offset),
    changedAt = timestampAt(StatxField.CTIME.offset),
)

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
