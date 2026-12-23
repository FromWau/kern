@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.copyInto
import com.fromwau.kern.path.toNodeBuffer
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.readByteArray
import kotlin.time.Instant

internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val fd = openNodeFile(path, nodeFs.constants.O_RDONLY, followLinks = followLinks, streams = streams)
    return nodeFileSource(fd, path) { closeNodeFile(fd, path) }
}

/** The file open as [fd] on [path] read from where it is, [close] closing it. */
internal fun nodeFileSource(
    fd: Int,
    path: Path,
    close: () -> Unit,
): FileSource {
    val buffer = allocateNodeBuffer(READ_CHUNK_BYTES)
    return ChunkedSource(
        READ_CHUNK_BYTES,
        readOnce = { chunk, size ->
            val count = nodeCall(path) { nodeFs.readSync(fd, buffer, 0, size) }
            buffer.copyInto(chunk, 0, count)
            count
        },
        readInfo = { fileInfoOf(fd, path) },
        onClose = close,
    )
}

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink {
    val constants = nodeFs.constants
    val flags = constants.O_WRONLY or constants.O_CREAT or if (append) constants.O_APPEND else 0
    val fd = openNodeFile(path, flags, creationMode = permissions ?: newMode, followLinks = followLinks)
        .withNodePermissions(path, permissions)
    // Emptied only once its mode is set, so a mode that cannot be set leaves the content as it was.
    if (!append) {
        failureOrNull { nodeCall(path) { nodeFs.ftruncateSync(fd, 0) } }?.let {
            closeQuietly(fd)
            throw it
        }
    }
    return DescriptorSink(path, fd, onClose = { closeNodeFile(fd, path) })
}

internal actual fun checkWritable(path: Path) {
    if (isOnFuse(path)) return openFileSink(path, append = true).close()
    nodeCall(path) { nodeFs.accessSync(path.toNodeBuffer(), WRITE_ACCESS) }
}

// W_OK of POSIX's access(2), the same number on every host.
private const val WRITE_ACCESS = 2

/** Whether [path] is on a FUSE file system, which Linux's `statfs` types by the magic number `FUSE_SUPER_MAGIC`. */
private fun isOnFuse(path: Path): Boolean = try {
    nodeFs.fileSystemType(path.toNodeBuffer()) == FUSE_SUPER_MAGIC
} catch (_: JsException) {
    false
}

private const val FUSE_SUPER_MAGIC = 0x65735546.toDouble()

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    val constants = nodeFs.constants
    val fd = openNodeFile(path, constants.O_RDWR or constants.O_CREAT or constants.O_EXCL, permissions ?: newMode)
        .withNodePermissions(path, permissions)
    return DescriptorFile(path, fd)
}

/** [this] descriptor, open on [path], with [permissions] set on it as [withPermissions] does; closed if that fails. */
internal fun Int.withNodePermissions(
    path: Path,
    permissions: Int?,
): Int = withPermissions(
    permissions,
    setMode = { opened, bits -> failureOrNull { nodeCall(path) { nodeFs.fchmodSync(opened, bits) } } },
    close = { closeQuietly(it) },
)

/**
 * Opens the file at [path] with [flags] as [openReadable] does, a new file getting [creationMode]. The open goes to
 * [at], where [path] was found to land.
 */
internal fun openNodeFile(
    path: Path,
    flags: Int,
    creationMode: Int = NEW_FILE_MODE,
    followLinks: Boolean = true,
    streams: Boolean = false,
    at: Path = path,
): Int = openReadable(streams, NodeOpening(path, flags, creationMode, followLinks, at))

/** The flag that keeps an open from following a link at its last name unless [followLinks], 0 on a host without one. */
internal fun nodeNoFollow(followLinks: Boolean): Int = if (followLinks) 0 else nodeFs.constants.O_NOFOLLOW ?: 0

/** What the file open as [fd] on [path] is, or throws why it could not be read. */
internal fun fileInfoOf(
    fd: Int,
    path: Path,
): FileInfo = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.toFileInfo()

internal fun closeNodeFile(
    fd: Int,
    path: Path,
) = nodeCall(path) { nodeFs.closeSync(fd) }

internal fun closeQuietly(fd: Int) {
    try {
        nodeFs.closeSync(fd)
    } catch (_: JsException) {
        // The failure that closed it is the one worth reporting.
    }
}

/**
 * One open of [path], going to [at], with [flags], over Node's file descriptors; Node has no way to clear `O_NONBLOCK`
 * again.
 */
private class NodeOpening(
    private val path: Path,
    private val flags: Int,
    private val creationMode: Int,
    private val followLinks: Boolean,
    private val at: Path,
) : DescriptorCalls<Int> {
    private var lastFailure: OsCallFailure? = null

    override fun open(nonBlocking: Boolean): Opened<Int> {
        val constants = nodeFs.constants
        val all = flags or
            nodeNoFollow(followLinks) or
            (if (nonBlocking) constants.O_NONBLOCK ?: 0 else 0)
        return try {
            Opened.Fd(nodeFs.openSync(at.toNodeBuffer(), all, creationMode))
        } catch (e: JsException) {
            val failure = e.asNodeFailure(path) ?: throw e
            lastFailure = failure
            Opened.Failed(failure.errno ?: UNKNOWN_ERRNO)
        }
    }

    override fun typeThere(): FileType? = typeOrNull(at, followLinks)

    override fun typeOf(fd: Int): FileType = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.fileType()

    override fun unblock(fd: Int): Exception? = null

    override fun close(fd: Int) = closeQuietly(fd)

    override fun failure(errno: Int): Exception = checkNotNull(lastFailure) { "no failed open" }
}

private const val UNKNOWN_ERRNO = -1

/** A sink writing straight to [fd], open on [path]; [onClose] runs on the first close. */
private class DescriptorSink(
    private val path: Path,
    private val fd: Int,
    private val onClose: () -> Unit,
) : FileSink {
    private var closed = false

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        val bytes = source.readByteArray(byteCount.toInt())
        val buffer = bytes.toNodeBuffer()
        writeEvery(
            bytes.size,
            path,
            writeOnce = { offset, left -> nodeCall(path) { nodeFs.writeSync(fd, buffer, offset, left) }.toLong() },
            failed = { null },
        )?.let { throw it.failure }
    }

    override fun setModifiedTime(time: Instant) = setModifiedAt(fd, path, time)

    override fun permissionBits(): Int? = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.permissionBits()

    override fun setPermissions(bits: Int) = nodeCall(path) { nodeFs.fchmodSync(fd, bits) }

    override fun info(): FileInfo = fileInfoOf(fd, path)

    override fun flush() = Unit

    override fun close() {
        if (closed) return
        closed = true
        onClose()
    }
}

/** A file held open as [fd], made at [path], which [moveTo] renames. */
private class DescriptorFile(
    private var path: Path,
    private var fd: Int,
) : HeldFile {
    private var closed = false

    override fun moveTo(target: Path) {
        renameOver(path, target)
        path = target
    }

    override fun setPermissions(bits: Int) = nodeCall(path) { nodeFs.fchmodSync(fd, bits) }

    override fun permissionBits(): Int? = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.permissionBits()

    override fun sink(): RawSink = DescriptorSink(path, fd, onClose = {})

    override fun source(): RawSource {
        var position = 0.0
        val buffer = allocateNodeBuffer(READ_CHUNK_BYTES)
        return ChunkedSource(
            READ_CHUNK_BYTES,
            readOnce = { chunk, size ->
                val count = nodeCall(path) { nodeFs.readAtSync(fd, buffer, size, position) }
                buffer.copyInto(chunk, 0, count)
                position += count
                count
            },
            readInfo = { info() },
            onClose = {},
        )
    }

    override fun setModifiedTime(time: Instant) = setModifiedAt(fd, path, time)

    override fun sync() = nodeCall(path) { nodeFs.fsyncSync(fd) }

    override fun keepForReading() {
        val constants = nodeFs.constants
        val flags = constants.O_RDONLY or (constants.O_NOFOLLOW ?: 0)
        val reading = try {
            nodeFs.openSync(path.toNodeBuffer(), flags, 0)
        } catch (e: JsException) {
            val failure = e.asNodeFailure(path) ?: throw e
            if (failure.ioCause != SystemCause.Denied) throw failure
            withOwnerRead { nodeCall(path) { nodeFs.openSync(path.toNodeBuffer(), flags, 0) } }
        }
        val writing = fd
        fd = reading
        closeNodeFile(writing, path)
    }

    /** Runs [open] while the file's owner may read it, then puts its mode back; throws why either failed. */
    private fun withOwnerRead(open: () -> Int): Int {
        val mode = info().permissions?.bits ?: return open()
        nodeCall(path) { nodeFs.fchmodSync(fd, mode or OWNER_READ) }
        val opened = try {
            open()
        } catch (e: Exception) {
            nodeCall(path) { nodeFs.fchmodSync(fd, mode) }
            throw e
        }
        try {
            nodeCall(path) { nodeFs.fchmodSync(fd, mode) }
        } catch (e: Exception) {
            closeQuietly(opened)
            throw e
        }
        return opened
    }

    override fun info(): FileInfo = fileInfoOf(fd, path)

    override fun close() {
        if (closed) return
        closed = true
        closeNodeFile(fd, path)
    }
}
