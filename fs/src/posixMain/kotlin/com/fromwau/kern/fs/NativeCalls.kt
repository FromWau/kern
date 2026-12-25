@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cName
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.toKString
import platform.posix.DIR
import platform.posix.O_NOFOLLOW
import platform.posix.dirent
import platform.posix.dup
import platform.posix.errno
import platform.posix.fdopendir
import platform.posix.fstat
import platform.posix.lstat
import platform.posix.readdir
import platform.posix.rewinddir
import platform.posix.stat
import platform.posix.strerror
import kotlin.time.Instant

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

    override val user: Long? get() = effectiveUserId

    override fun openAt(
        folder: Int,
        name: OsString,
        flags: Int,
        mode: Int,
    ): Int = negatedErrno(com.fromwau.kern.fs.openAt(folder, name, flags, mode))

    override fun close(descriptor: Int) {
        val _ = platform.posix.close(descriptor)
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

private fun stat.toPosixStatus(): PosixStatus = PosixStatus(
    key = key(),
    mode = st_mode.toInt(),
    links = st_nlink.convert(),
    user = st_uid.toLong(),
    size = st_size.convert(),
    modifiedAt = modifiedAt(),
    changedAt = changedAt(),
)

/** This status's `mtime`, when the content was last written. */
internal expect fun stat.modifiedAt(): Instant

/** This status's `ctime`, when the content or the attributes last changed. */
internal expect fun stat.changedAt(): Instant
