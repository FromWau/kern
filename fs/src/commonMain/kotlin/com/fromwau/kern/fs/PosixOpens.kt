package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.time.Instant
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.readByteArray

/**
 * The file one open through [calls] is about: [name] in the folder open as [folder], or the whole [path] from the
 * working directory. [path] names the file in what a failure says. With [followLinks] false, a symlink at [name] is
 * refused rather than followed.
 */
internal class Opening(
    val calls: PosixCalls,
    val path: Path,
    val folder: Int = calls.workingDirectory,
    val name: OsString = path.toOsString(),
    val followLinks: Boolean = true,
) {
    /** Whether [name] is a whole path rather than one name in a folder held open. */
    val isByPath: Boolean get() = folder == calls.workingDirectory

    /** The flag that keeps the open from following a link at [name], when it may not. */
    val noFollow: Int get() = if (followLinks) 0 else calls.noFollow

    fun failure(errno: Int): OsCallFailure = calls.failure(errno, about = path)
}

/** The open of [path] where [target] says it lands. */
internal fun PosixCalls.opening(
    path: Path,
    target: WriteTarget,
): Opening = Opening(this, path, name = target.path.toOsString(), followLinks = target.followLinks)

/** The status of the file this names, a link followed only when the open would follow it; null where unknown. */
internal fun Opening.statusThere(): PosixStatus? {
    val looked = if (followLinks) {
        calls.lookUp(path, followLinks = true)
    } else {
        calls.statusAt(folder, name, followLast = false)
    }
    return looked.orNull()
}

/** [openFileSource] of what this names. */
internal fun Opening.openSource(streams: Boolean = false): FileSource {
    val descriptor = openRegularFile(flags = 0, streams = streams)
    return calls.source(
        descriptor,
        path,
        read = { chunk, size -> calls.read(descriptor, chunk, size) },
        onClose = { calls.closeOrThrow(descriptor, path) },
    )
}

/** [openFileSink] of what this names. */
internal fun Opening.openSink(
    append: Boolean,
    permissions: Int?,
    newMode: Int,
): FileSink {
    val descriptor = openWithMode(permissions, newMode) { openForWriting(append, it) }
    // Emptied only once its mode is set, so a mode that cannot be set leaves the content as it was.
    if (!append) {
        calls.failureOrNull(calls.empty(descriptor), path)?.let {
            calls.close(descriptor)
            throw it
        }
    }
    return PosixSink(calls, path, descriptor, onClose = { calls.closeOrThrow(descriptor, path) })
}

/** [createHeldFile] of what this names, which moves within the folder it was made in. */
internal fun Opening.createHeldFile(
    permissions: Int?,
    newMode: Int,
): HeldFile = PosixHeldFile(this, openWithMode(permissions, newMode, ::createRegularFile))

/** [checkWritable] of what this names. */
internal fun Opening.checkWritable() {
    if (calls.isOnFuse(folder, path)) {
        return openSink(append = true, permissions = null, NEW_FILE_MODE).close()
    }
    calls.failureOrNull(calls.mayWriteAt(folder, name), path)?.let { throw it }
}

/**
 * Runs [open] with the mode a file it creates gets, [permissions] when given so it is never wider, else [newMode], and
 * then sets [permissions] on the open descriptor too, since the umask can narrow a new file's mode and one already
 * there has its own. Throws why the mode could not be set, the descriptor closed.
 */
internal inline fun Opening.openWithMode(
    permissions: Int?,
    newMode: Int,
    open: (creationMode: Int) -> Int,
): Int = open(permissions ?: newMode).withPermissions(
    permissions,
    setMode = { descriptor, bits -> calls.failureOrNull(calls.setPermissions(descriptor, bits), path) },
    close = { calls.close(it) },
)

/** [openSink]'s open, creating a missing file with [creationMode]. */
internal fun Opening.openForWriting(
    append: Boolean,
    creationMode: Int,
): Int {
    val flags = calls.openFlags
    return openRegularFile(flags.writeOnly or flags.create or if (append) flags.append else 0, creationMode)
}

/** [createHeldFile]'s open, creating the file with [creationMode]. */
internal fun Opening.createRegularFile(creationMode: Int): Int {
    val flags = calls.openFlags
    return openRegularFile(flags.readWrite or flags.create or flags.exclusive, creationMode)
}

/**
 * Opens what this names with [flags], creating a file with [creationMode] where they say so, as [openReadable] does.
 * Throws why it could not open.
 */
internal fun Opening.openRegularFile(
    flags: Int,
    creationMode: Int = NEW_FILE_MODE,
    streams: Boolean = false,
): Int = openReadable(streams, OpeningCalls(this, flags, creationMode))

/** One open of what [opening] names with [flags], a file it creates getting [creationMode]. */
private class OpeningCalls(
    private val opening: Opening,
    private val flags: Int,
    private val creationMode: Int,
) : DescriptorCalls<Int> {
    private val calls = opening.calls

    override fun open(nonBlocking: Boolean): Opened<Int> {
        val waiting = if (nonBlocking) calls.openFlags.nonBlocking else 0
        val allFlags = flags or opening.noFollow or calls.openFlags.closeOnExec or waiting
        // An open that may create the file cannot be followed to it, since nothing is there to look up yet.
        val byName = !opening.isByPath || flags and calls.openFlags.create != 0
        val descriptor = if (byName) {
            calls.openAt(opening.folder, opening.name, allFlags, creationMode)
        } else {
            calls.reaching(opening.path, opening.followLinks) { folder, name ->
                calls.openAt(folder, name, allFlags, creationMode)
            }
        }
        return if (descriptor < 0) Opened.Failed(-descriptor) else Opened.Fd(descriptor)
    }

    override fun typeThere(): FileType? = opening.statusThere()?.type

    override fun typeOf(fd: Int): FileType = calls.statusOf(fd).orThrow(calls, about = opening.path).type

    override fun unblock(fd: Int): Exception? = calls.failureOrNull(calls.makeWaiting(fd), opening.path)

    override fun close(fd: Int) = calls.close(fd)

    override fun failure(errno: Int): Exception = opening.failure(errno)
}

/** Writes all of [bytes] to [descriptor], open on [path], answering how many went in before it could not, and why. */
internal fun PosixCalls.writeAll(
    descriptor: Int,
    bytes: ByteArray,
    path: Path,
): Unwritten? {
    var answer = 0
    return writeEvery(
        bytes.size,
        path,
        writeOnce = { offset, left ->
            answer = write(descriptor, bytes, offset, left)
            answer.toLong()
        },
        failed = { failure(-answer, about = path) },
    )
}

/** `close` of [descriptor], open on [path], throwing why it failed. */
internal fun PosixCalls.closeOrThrow(
    descriptor: Int,
    path: Path,
) {
    failureOrNull(tryClose(descriptor), path)?.let { throw it }
}

/** Throws why [answer], from a call on this file, failed, where it did. */
private fun PosixCalls.check(
    answer: Int,
    path: Path,
) {
    failureOrNull(answer, path)?.let { throw it }
}

/** The file [opening] made, held open as [descriptor], which [moveTo] renames where it was made. */
private class PosixHeldFile(
    private val opening: Opening,
    private var descriptor: Int,
) : HeldFile {
    private val calls = opening.calls
    private var path = opening.path
    private var closed = false

    /** What names [path] in the folder the file was made in. */
    private fun nameOf(path: Path): OsString = if (opening.isByPath) path.toOsString() else path.nameOrEmpty()

    override fun moveTo(target: Path) {
        calls.check(calls.renameAt(opening.folder, nameOf(path), opening.folder, nameOf(target)), path)
        path = target
    }

    override fun setPermissions(bits: Int) = calls.check(calls.setPermissions(descriptor, bits), path)

    override fun permissionBits(): Int? = info().permissions?.bits

    override fun sink(): RawSink = PosixSink(calls, path, descriptor, onClose = {})

    override fun source(): RawSource {
        var offset = 0L
        return calls.source(
            descriptor,
            path,
            read = { chunk, size ->
                val count = calls.read(descriptor, chunk, size, from = offset)
                if (count > 0) offset += count
                count
            },
            onClose = {},
        )
    }

    override fun setModifiedTime(time: Instant) = calls.check(calls.setModifiedTime(descriptor, time), path)

    override fun sync() = calls.check(calls.sync(descriptor), path)

    override fun keepForReading() {
        var reading = openForReading()
        if (reading == -(Errno.EACCES.valueHere() ?: 0)) reading = withOwnerRead(::openForReading)
        calls.check(reading, path)
        val writing = descriptor
        descriptor = reading
        calls.closeOrThrow(writing, path)
    }

    private fun openForReading(): Int =
        calls.openAt(opening.folder, nameOf(path), calls.noFollow or calls.openFlags.closeOnExec)

    /**
     * Runs [open] while the file's owner may read it, then puts its mode back, for a file given a mode that lets its
     * owner write but not read it. Answers what [open] did.
     */
    private fun withOwnerRead(open: () -> Int): Int {
        val mode = calls.statusOf(descriptor).orThrow(calls, about = path).mode and PERMISSION_BITS
        calls.check(calls.setPermissions(descriptor, mode or OWNER_READ), path)
        val opened = open()
        val failure = calls.failureOrNull(calls.setPermissions(descriptor, mode), path) ?: return opened
        if (opened >= 0) calls.close(opened)
        throw failure
    }

    override fun info(): FileInfo = calls.infoOf(descriptor, path)

    override fun close() {
        if (closed) return
        closed = true
        calls.closeOrThrow(descriptor, path)
    }
}

/**
 * A source over what [read] reads of [path], open as [descriptor], answering as [PosixCalls.read] does. [onClose] runs
 * on the first close.
 */
private fun PosixCalls.source(
    descriptor: Int,
    path: Path,
    read: (chunk: ByteArray, size: Int) -> Int,
    onClose: () -> Unit,
): FileSource = ChunkedSource(
    READ_CHUNK_BYTES,
    readOnce = { chunk, size -> read(chunk, size).also { check(it, path) } },
    readInfo = { infoOf(descriptor, path) },
    onClose = onClose,
)

/** A sink writing straight to [descriptor], open on [path]; [onClose] runs on the first close. */
private class PosixSink(
    private val calls: PosixCalls,
    private val path: Path,
    private val descriptor: Int,
    private val onClose: () -> Unit,
) : FileSink {
    private var closed = false

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        calls.writeAll(descriptor, source.readByteArray(byteCount.toInt()), path)?.let { throw it.failure }
    }

    override fun setModifiedTime(time: Instant) = calls.check(calls.setModifiedTime(descriptor, time), path)

    override fun permissionBits(): Int = info().permissions?.bits ?: 0

    override fun setPermissions(bits: Int) = calls.check(calls.setPermissions(descriptor, bits), path)

    override fun info(): FileInfo = calls.infoOf(descriptor, path)

    // Every write goes straight to the descriptor, so nothing is held back to flush.
    override fun flush() = Unit

    override fun close() {
        if (closed) return
        closed = true
        onClose()
    }
}
