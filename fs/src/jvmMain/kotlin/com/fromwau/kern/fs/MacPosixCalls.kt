package com.fromwau.kern.fs

import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.ffm.cString
import com.fromwau.kern.ffm.libcHandle
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT
import kotlin.time.Instant

// macOS's numbers, which its headers give and Linux gives to something else.
private const val AT_SYMLINK_NOFOLLOW = 0x20
private const val AT_REMOVEDIR = 0x80
private const val AT_EACCESS = 0x10
private const val UTIME_OMIT = -2L
private const val RENAME_EXCL = 4
private const val O_EXEC = 0x40000000

/** `F_FULLFSYNC`, which also empties the drive's own cache. */
private const val F_FULLFSYNC = 51

/** `F_GETPATH_NOFIRMLINK`, there since macOS 10.15. */
private const val F_GETPATH_NOFIRMLINK = 102

// struct stat with a 64-bit inode, the same on Intel and Apple chips.
private const val STAT_BYTES = 144L
private const val TIMESPEC_NANOS = 8L

/** The fields of macOS's `struct stat` fs reads, by their byte offsets. */
private enum class StatField(val offset: Long) {
    DEV(0L),
    MODE(4L),
    NLINK(6L),
    INO(8L),
    UID(16L),
    GID(20L),
    MTIME(48L),
    CTIME(64L),
    SIZE(96L),
}

private const val DIRENT_BYTES = 1048L

/** The fields of macOS's `struct dirent` with a 64-bit inode a listing reads, by their byte offsets. */
private enum class MacDirentField(val offset: Long) {
    NAME_LENGTH(18L),
    NAME(21L),
}

/** [PosixCalls] on macOS. */
internal class MacPosixCalls : FfmPosixCalls() {
    private val fstat = libcHandle(wideInode("fstat"), FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS), errnoState)
    private val fstatat = libcHandle(
        wideInode("fstatat"),
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val dup = libcHandle("dup", FunctionDescriptor.of(JAVA_INT, JAVA_INT), errnoState)
    private val fdopendir = libcHandle(wideInode("fdopendir"), FunctionDescriptor.of(ADDRESS, JAVA_INT), errnoState)
    private val rewinddir = libcHandle(wideInode("rewinddir"), FunctionDescriptor.ofVoid(ADDRESS))
    private val closedir = libcHandle("closedir", FunctionDescriptor.of(JAVA_INT, ADDRESS))

    // readdir answers null both at the end and on a failure, which only an errno cleared before it tells apart, and
    // java.lang.foreign cannot clear one. readdir_r answers the errno itself.
    private val readdir = libcHandle(
        wideInode("readdir_r"),
        FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
    )
    private val renameatxNp = libcHandle(
        "renameatx_np",
        FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT),
        errnoState,
    )
    private val geteuid = libcHandle("geteuid", FunctionDescriptor.of(JAVA_INT))

    override val removeFolderFlag: Int = AT_REMOVEDIR

    override val noFollowFlag: Int = AT_SYMLINK_NOFOLLOW

    override val effectiveUserFlag: Int = AT_EACCESS

    override val omitTime: Long = UTIME_OMIT

    override val lockLayout = macLockLayout

    // As native: O_SEARCH, which is O_EXEC with O_DIRECTORY.
    override val searchOpen: Int =
        O_EXEC or OpenFlag.DIRECTORY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.CLOEXEC.bit

    // macOS has no O_PATH, so the folder is held readable.
    override val traversalOpen: Int = FOLDER_OPEN

    override val traversalReads: Boolean = true

    override val user: Long get() = (geteuid.invokeWithArguments() as Int).toUInt().toLong()

    override fun statusOf(descriptor: Int): Answer<PosixStatus> =
        status { state, _, info -> fstat.invokeWithArguments(state, descriptor, info) as Int }

    override fun statusAt(
        folder: Int,
        name: OsString,
        followLast: Boolean,
    ): Answer<PosixStatus> = status { state, arena, info ->
        val flags = if (followLast) 0 else AT_SYMLINK_NOFOLLOW
        fstatat.invokeWithArguments(state, folder, cString(arena, name.encodedBytes()), info, flags) as Int
    }

    private inline fun status(
        look: (state: MemorySegment, arena: Arena, info: MemorySegment) -> Int,
    ): Answer<PosixStatus> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        val info = arena.allocate(STAT_BYTES, Long.SIZE_BYTES.toLong())
        if (look(state, arena, info) == 0) {
            Answer.Given(info.macStatus())
        } else {
            Answer.Failed(CapturedErrno.of(state))
        }
    }

    override fun reopenReadable(folder: Int): Int = openAt(folder, CURRENT_DIR, listOpen)

    // As native: some file systems, such as SMB, know no F_FULLFSYNC, and a failed write of the data must not turn into
    // the success a second fsync may answer.
    override fun sync(descriptor: Int): Int {
        val answer = fcntl(descriptor, F_FULLFSYNC, 0)
        return if (answer >= 0 || -answer == Errno.EIO.valueHere()) answer else super.sync(descriptor)
    }

    // As native, which does not know whether macFUSE answers access checks as Linux FUSE does.
    override fun isOnFuse(
        folder: Int,
        path: Path,
    ): Boolean = false

    // As native: macOS's lists do not change what the mode says of the group.
    override fun accessListOf(descriptor: Int): AccessList? = null

    override fun renameExclusiveAt(
        folder: Int,
        from: OsString,
        to: OsString,
    ): Int = answered { state, arena ->
        val old = cString(arena, from.encodedBytes())
        val new = cString(arena, to.encodedBytes())
        renameatxNp.invokeWithArguments(state, folder, old, folder, new, RENAME_EXCL) as Int
    }

    override fun namesIn(descriptor: Int): Answer<List<OsString>> = Arena.ofConfined().use { arena ->
        val state = CapturedErrno.allocate(arena)
        // fdopendir takes over the descriptor it is handed and closes it, so it gets a copy of this one.
        val copy = dup.invokeWithArguments(state, descriptor) as Int
        if (copy < 0) return Answer.Failed(CapturedErrno.of(state))
        val stream = fdopendir.invokeWithArguments(state, copy) as MemorySegment
        if (stream == MemorySegment.NULL) {
            close(copy)
            return Answer.Failed(CapturedErrno.of(state))
        }
        // A dup shares the read offset, so a listing before this one would leave the stream at its end.
        rewinddir.invokeWithArguments(stream)
        val entry = arena.allocate(DIRENT_BYTES, Long.SIZE_BYTES.toLong())
        val result = arena.allocate(ADDRESS)
        try {
            folderNames {
                val errno = readdir.invokeWithArguments(stream, entry, result) as Int
                when {
                    errno != 0 -> FolderRead.Failed(errno)
                    result.get(ADDRESS, 0L) == MemorySegment.NULL -> FolderRead.End
                    else -> FolderRead.Entry(entry.macEntryName())
                }
            }
        } finally {
            val _ = closedir.invokeWithArguments(stream) as Int
        }
    }

    override fun placeOf(descriptor: Int): Path? = Arena.ofConfined().use { arena ->
        val buffer = arena.allocate(PATH_MAX_BYTES.toLong())
        // Without firmlinks, as native asks, so a place is the names above it joined.
        if (fcntl(descriptor, F_GETPATH_NOFIRMLINK, buffer) < 0) return null
        val place = buffer.toArray(JAVA_BYTE).takeWhile { it != 0.toByte() }.toByteArray()
        Path(OsString.fromSystemBytes(place)).takeIf { it.isAbsolute }
    }
}

/**
 * The symbol of [name] that takes structs with a 64-bit inode: on Intel the plain name is an older layout, which reads
 * as garbage; Apple chips have only the new one, by the plain name.
 */
private fun wideInode(name: String): String =
    if (System.getProperty("os.arch") == "aarch64") name else "$name\$INODE64"

/** macOS's `struct flock`: the start and the length, the pid, then the type. */
internal val macLockLayout = LockLayout(bytes = 24L, type = 20L, pid = 16L, writeLock = 3)

/** What macOS's `struct stat` in this segment holds. */
internal fun MemorySegment.macStatus(): PosixStatus = PosixStatus(
    key = FileKey(
        device = get(JAVA_INT, StatField.DEV.offset).toLong(),
        inode = get(JAVA_LONG, StatField.INO.offset),
    ),
    mode = get(JAVA_SHORT, StatField.MODE.offset).toInt() and 0xffff,
    links = get(JAVA_SHORT, StatField.NLINK.offset).toInt() and 0xffff,
    user = get(JAVA_INT, StatField.UID.offset).toUInt().toLong(),
    group = get(JAVA_INT, StatField.GID.offset),
    size = get(JAVA_LONG, StatField.SIZE.offset),
    modifiedAt = timespecAt(StatField.MTIME.offset),
    changedAt = timespecAt(StatField.CTIME.offset),
)

private fun MemorySegment.timespecAt(offset: Long): Instant =
    Instant.fromEpochSeconds(get(JAVA_LONG, offset), get(JAVA_LONG, offset + TIMESPEC_NANOS))

/** The name in macOS's `struct dirent` in this segment. */
internal fun MemorySegment.macEntryName(): OsString {
    val length = get(JAVA_SHORT, MacDirentField.NAME_LENGTH.offset).toUShort().toLong()
    return OsString.fromSystemBytes(asSlice(MacDirentField.NAME.offset, length).toArray(JAVA_BYTE))
}
