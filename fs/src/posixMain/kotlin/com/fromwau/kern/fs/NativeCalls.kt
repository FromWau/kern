@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cName
import kotlin.time.Instant
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import platform.posix.DIR
import platform.posix.F_DUPFD_CLOEXEC
import platform.posix.F_GETFL
import platform.posix.F_GETLK
import platform.posix.F_SETFL
import platform.posix.F_SETLK
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_APPEND
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_NONBLOCK
import platform.posix.O_RDWR
import platform.posix.O_WRONLY
import platform.posix.SEEK_SET
import platform.posix.W_OK
import platform.posix.dirent
import platform.posix.dup
import platform.posix.errno
import platform.posix.fchown
import platform.posix.fcntl
import platform.posix.fdopendir
import platform.posix.flock
import platform.posix.fstat
import platform.posix.ftruncate
import platform.posix.lstat
import platform.posix.pread
import platform.posix.read
import platform.posix.readdir
import platform.posix.rewinddir
import platform.posix.stat
import platform.posix.strerror
import platform.posix.write

/** This process's [NativePosixCalls]. */
internal val NativeCalls: PosixCalls = NativePosixCalls()

/**
 * [PosixCalls] through Kotlin/Native's bindings, each errno read before anything else can change it. A folder's entries
 * are read by [readEntry].
 */
internal class NativePosixCalls(
    private val readEntry: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
) : PosixCalls {
    override val workingDirectory: Int get() = WORKING_DIRECTORY

    override val noFollow: Int get() = O_NOFOLLOW

    override val searchOpen: Int get() = SEARCH_OPEN

    override val listOpen: Int get() = READABLE_OPEN or O_NOFOLLOW

    override val traversalOpen: Int get() = TRAVERSAL_OPEN

    override val traversalReads: Boolean get() = TRAVERSAL_READS

    override val openFlags = PosixOpenFlags(
        writeOnly = O_WRONLY,
        readWrite = O_RDWR,
        create = O_CREAT,
        exclusive = O_EXCL,
        append = O_APPEND,
        nonBlocking = O_NONBLOCK,
        closeOnExec = O_CLOEXEC,
    )

    override val user: Long? get() = effectiveUserId

    override fun openAt(
        folder: Int,
        name: OsString,
        flags: Int,
        mode: Int,
    ): Int = negatedErrno(com.fromwau.kern.fs.openAt(folder, name, flags, mode))

    override fun tryClose(descriptor: Int): Int = negatedErrno(platform.posix.close(descriptor))

    override fun reopenReadable(folder: Int): Int = negatedErrno(com.fromwau.kern.fs.reopenReadable(folder))

    override fun read(
        descriptor: Int,
        into: ByteArray,
        size: Int,
        from: Long?,
    ): Int = into.usePinned { pinned ->
        val start = pinned.addressOf(0)
        retried {
            if (from == null) {
                read(descriptor, start, size.convert()).convert()
            } else {
                pread(descriptor, start, size.convert(), from.convert()).convert()
            }
        }
    }

    override fun write(
        descriptor: Int,
        bytes: ByteArray,
        offset: Int,
        size: Int,
    ): Int = bytes.usePinned { pinned ->
        retried { write(descriptor, pinned.addressOf(offset), size.convert()).convert() }
    }

    override fun empty(descriptor: Int): Int = retried { ftruncate(descriptor, 0) }

    override fun sync(descriptor: Int): Int = retried { forceToDisk(descriptor) }

    override fun setPermissions(
        descriptor: Int,
        bits: Int,
    ): Int = negatedErrno(setDescriptorPermissionBits(descriptor, bits))

    override fun setModifiedTime(
        descriptor: Int,
        time: Instant,
    ): Int = retried { setDescriptorModifiedTime(descriptor, time) }

    override fun changeGroup(
        descriptor: Int,
        group: Int,
    ): Int = retried { fchown(descriptor, UNCHANGED_OWNER, group.toUInt()) }

    override fun changeGroupAt(
        folder: Int,
        name: OsString,
        group: Int,
    ): Int = negatedErrno(com.fromwau.kern.fs.changeGroupAt(folder, name, group.toUInt()))

    override fun mayWriteAt(
        folder: Int,
        name: OsString,
    ): Int = negatedErrno(accessAt(folder, name, W_OK))

    override fun isOnFuse(
        folder: Int,
        path: Path,
    ): Boolean = com.fromwau.kern.fs.isOnFuse(folder, path)

    override fun makeWaiting(descriptor: Int): Int {
        val status = fcntl(descriptor, F_GETFL)
        return negatedErrno(if (status < 0) status else fcntl(descriptor, F_SETFL, status and O_NONBLOCK.inv()))
    }

    override fun copyFrom(
        descriptor: Int,
        least: Int,
    ): Int = negatedErrno(fcntl(descriptor, F_DUPFD_CLOEXEC, least))

    override fun accessListOf(descriptor: Int): AccessList? = com.fromwau.kern.fs.accessListOf(descriptor)

    override fun tryLock(descriptor: Int): Int = memScoped {
        val request = alloc<flock>()
        request.requestWriteLock()
        retried { fcntl(descriptor, F_SETLK, request.ptr) }
    }

    override fun lockHolder(descriptor: Int): Long? = memScoped {
        val request = alloc<flock>()
        request.requestWriteLock()
        val answered = retried { fcntl(descriptor, F_GETLK, request.ptr) } >= 0
        // Let go of between the attempt and the question.
        if (answered && request.l_type.toInt() != F_UNLCK) lockHolderOrNull(request.l_pid) else null
    }

    override fun statusOf(descriptor: Int): Answer<PosixStatus> = status { fstat(descriptor, it.ptr) }

    // A whole path goes to stat and lstat, which on Linux need no descriptor, where a name in a folder does.
    override fun statusAt(
        folder: Int,
        name: OsString,
        followLast: Boolean,
    ): Answer<PosixStatus> = status { info ->
        when {
            folder != WORKING_DIRECTORY && followLast -> statusThroughAt(folder, name, info.ptr)
            folder != WORKING_DIRECTORY -> com.fromwau.kern.fs.statusAt(folder, name, info.ptr)
            followLast -> memScoped { stat(cName(name), info.ptr) }
            else -> memScoped { lstat(cName(name), info.ptr) }
        }
    }

    private inline fun status(look: (stat) -> Int): Answer<PosixStatus> = memScoped {
        val info = alloc<stat>()
        if (look(info) == 0) Answer.Given(info.toPosixStatus()) else Answer.Failed(errno)
    }

    override fun readLinkAt(
        folder: Int,
        name: OsString,
        room: Int,
    ): Answer<ByteArray> = memScoped {
        val buffer = allocArray<ByteVar>(room)
        val length = com.fromwau.kern.fs.readLinkAt(folder, name, buffer, room)
        if (length < 0) Answer.Failed(errno) else Answer.Given(buffer.readBytes(length))
    }

    override fun makeFolderAt(
        folder: Int,
        name: OsString,
        mode: Int,
    ): Int = negatedErrno(com.fromwau.kern.fs.makeFolderAt(folder, name, mode))

    override fun removeAt(
        folder: Int,
        name: OsString,
        isFolder: Boolean,
    ): Int = negatedErrno(com.fromwau.kern.fs.removeAt(folder, name, isFolder))

    override fun renameAt(
        fromFolder: Int,
        from: OsString,
        toFolder: Int,
        to: OsString,
    ): Int = negatedErrno(com.fromwau.kern.fs.renameAt(fromFolder, from, toFolder, to))

    override fun renameExclusiveAt(
        folder: Int,
        from: OsString,
        to: OsString,
    ): Int = -com.fromwau.kern.fs.renameExclusiveAt(folder, from, to)

    override fun symlinkAt(
        target: OsString,
        folder: Int,
        name: OsString,
    ): Int = negatedErrno(com.fromwau.kern.fs.symlinkAt(Path(target), folder, name))

    override fun namesIn(descriptor: Int): Answer<List<OsString>> {
        // fdopendir takes over the descriptor it is handed and closes it, so it gets a copy of this one.
        val copy = dup(descriptor)
        if (copy < 0) return Answer.Failed(errno)
        val stream = fdopendir(copy) ?: return Answer.Failed(errno).also { close(copy) }
        // A dup shares the read offset, so a listing before this one would leave the stream at its end.
        rewinddir(stream)
        return stream.namesThenClosed(readEntry)
    }

    override fun placeOf(descriptor: Int): Path? = placeOfDescriptor(descriptor)

    override fun reason(errno: Int): String = strerror(errno)?.toKString() ?: "errno $errno"
}

/** [answer] of the C call just made, or the errno it failed with, negated. */
private fun negatedErrno(answer: Int): Int = if (answer == -1) -errno else answer

/** [call] made again after EINTR: what it answers, or the errno it failed with, negated. */
private inline fun retried(call: () -> Int): Int = negatedErrno(retryingInterrupted(call))

private fun flock.requestWriteLock() {
    l_type = F_WRLCK.convert()
    l_whence = SEEK_SET.convert()
    l_start = 0
    l_len = 0 // 0 reaches end of file, so the whole file
}

/** The id `fchown` takes as "leave this one as it is", -1 as an unsigned 32-bit id. */
private const val UNCHANGED_OWNER = UInt.MAX_VALUE

/** The Linux access control list of the file open as [descriptor], or null for none. */
internal expect fun accessListOf(descriptor: Int): AccessList?

internal fun stat.key(): FileKey = FileKey(deviceId(), st_ino.convert<Long>())

/** `st_dev`, whose `dev_t` is unsigned on Linux and signed on Apple, so each target converts its own. */
internal expect fun stat.deviceId(): Long

/** `fchmod` on [descriptor], answering 0 or -1 as it does. Declared per target for the reason [setPermissionBits] is. */
internal expect fun setDescriptorPermissionBits(
    descriptor: Int,
    bits: Int,
): Int

private fun stat.toPosixStatus(): PosixStatus = PosixStatus(
    key = key(),
    mode = st_mode.toInt(),
    links = st_nlink.convert(),
    user = st_uid.toLong(),
    group = st_gid.toInt(),
    size = st_size.convert(),
    modifiedAt = modifiedAt(),
    changedAt = changedAt(),
)

/** This status's `mtime`, when the content was last written. */
internal expect fun stat.modifiedAt(): Instant

/** This status's `ctime`, when the content or the attributes last changed. */
internal expect fun stat.changedAt(): Instant
