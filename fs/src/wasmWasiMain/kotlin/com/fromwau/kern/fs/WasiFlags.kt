package com.fromwau.kern.fs

/** WASI preview1's `oflags`: how `path_open` opens, creating or truncating. */
internal enum class OpenFlag(val bit: Int) {
    CREAT(1),
    DIRECTORY(2),
    EXCL(4),
    TRUNC(8),
}

/** WASI preview1's `lookupflags`: how a call resolves the last name of its path. */
internal enum class LookupFlag(val bit: Int) {
    SYMLINK_FOLLOW(1),
    ;

    companion object {
        /** The lookup flags for a call that follows a symlink at the last name only when [follow]. */
        fun following(follow: Boolean): Int = if (follow) SYMLINK_FOLLOW.bit else 0
    }
}

/** WASI preview1's `fdflags`: how writes through an open file descriptor behave. */
internal enum class FdFlag(val bit: Int) {
    APPEND(1),
    DSYNC(2),
    NONBLOCK(4),
    RSYNC(8),
    SYNC(16),
}

/** WASI preview1's `fstflags`: which times a `filestat_set_times` call sets, to the time given or to now. */
internal enum class FstFlag(val bit: Int) {
    ATIM(1),
    ATIM_NOW(2),
    MTIM(4),
    MTIM_NOW(8),
}

/** WASI preview1's `whence`: what an `fd_seek` offset counts from. */
internal enum class Whence(val value: Int) {
    SET(0),
    CUR(1),
    END(2),
}

/** WASI preview1's `filetype`, as a `filestat` or `dirent` holds it, and the [FileType] kern names it by. */
internal enum class WasiFileType(
    val value: Int,
    val fileType: FileType,
) {
    UNKNOWN(0, FileType.Other),
    BLOCK_DEVICE(1, FileType.BlockDevice),
    CHARACTER_DEVICE(2, FileType.CharacterDevice),
    DIRECTORY(3, FileType.Directory),
    REGULAR_FILE(4, FileType.Regular),
    SOCKET_DGRAM(5, FileType.Socket),
    SOCKET_STREAM(6, FileType.Socket),
    SYMBOLIC_LINK(7, FileType.Symlink),
    ;

    companion object {
        /** The file type WASI numbers [value], or null for a number preview1 does not name. */
        fun fromOrNull(value: Int): WasiFileType? = entries.firstOrNull { it.value == value }
    }
}

/** WASI preview1's `rights`, by their bit, and the sets of them kern asks `path_open` for. */
internal enum class Right(val bit: Int) {
    FD_DATASYNC(0),
    FD_READ(1),
    FD_SEEK(2),
    FD_FDSTAT_SET_FLAGS(3),
    FD_SYNC(4),
    FD_TELL(5),
    FD_WRITE(6),
    FD_ADVISE(7),
    FD_ALLOCATE(8),
    PATH_CREATE_DIRECTORY(9),
    PATH_CREATE_FILE(10),
    PATH_LINK_SOURCE(11),
    PATH_LINK_TARGET(12),
    PATH_OPEN(13),
    FD_READDIR(14),
    PATH_READLINK(15),
    PATH_RENAME_SOURCE(16),
    PATH_RENAME_TARGET(17),
    PATH_FILESTAT_GET(18),
    PATH_FILESTAT_SET_SIZE(19),
    PATH_FILESTAT_SET_TIMES(20),
    FD_FILESTAT_GET(21),
    FD_FILESTAT_SET_SIZE(22),
    FD_FILESTAT_SET_TIMES(23),
    PATH_SYMLINK(24),
    PATH_REMOVE_DIRECTORY(25),
    PATH_UNLINK_FILE(26),
    POLL_FD_READWRITE(27),
    ;

    val mask: Long get() = 1L shl bit

    companion object {
        // Node's WASI opens for writing when any of these is asked, so a read or a folder open must leave them out.
        private val writing = listOf(FD_DATASYNC, FD_WRITE, FD_ALLOCATE, FD_FILESTAT_SET_SIZE)

        // Node's WASI opens for reading when any of these is asked, so a write-only open must leave them out.
        private val reading = listOf(FD_READ, FD_READDIR)

        private val all: Long = entries.fold(0L) { rights, right -> rights or right.mask }

        /** Every right a file opened for reading and writing may use. */
        val READ_AND_WRITE_FILE: Long = all

        /** The rights of a file opened for reading only. */
        val READ_FILE: Long = all without writing

        /** The rights of a file opened for writing only. */
        val WRITE_FILE: Long = all without reading

        /** The rights of a folder opened to look up and list the names in it. */
        val FOLDER: Long = all without writing

        private infix fun Long.without(rights: List<Right>): Long =
            rights.fold(this) { left, right -> left and right.mask.inv() }
    }
}

/** WASI preview1's `clockid`: which clock a clock call or a clock subscription reads. */
internal enum class ClockId(val id: Int) {
    REALTIME(0),
    MONOTONIC(1),
    PROCESS_CPUTIME_ID(2),
    THREAD_CPUTIME_ID(3),
}

/** WASI preview1's `eventtype`: what a `poll_oneoff` subscription waits for, the tag of its union. */
internal enum class EventType(val tag: Byte) {
    CLOCK(0),
    FD_READ(1),
    FD_WRITE(2),
}
