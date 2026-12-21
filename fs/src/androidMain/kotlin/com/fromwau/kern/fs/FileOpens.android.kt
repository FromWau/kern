package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.Path as JavaPath

// Os.rename says why it failed by errno, where java.nio leaves a rename refused as busy untyped.
internal actual fun renameOver(
    from: Path,
    to: Path,
) {
    val fromText = from.toStringOrNull()
    val toText = to.toStringOrNull()
    if (fromText == null || toText == null) {
        val _ = nioCall(from, followLast = false) {
            nioCall(to, followLast = false) { Files.move(from.toNio(), to.toNio(), StandardCopyOption.ATOMIC_MOVE) }
        }
        return
    }
    osCall(from) { Os.rename(fromText, toText) }
}

/**
 * Opens [path] for reading as Linux native does, so [FileSource.info] describes the open file itself. Without
 * [streams] the open never waits on a FIFO; Linux ignores the non-blocking flag that leaves on a regular file.
 */
internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource = byOsOrNio(
    path,
    followLast = followLinks,
    os = { text -> openByOs(path, text, followLinks, streams) },
    nio = { nio -> openByNio(path, nio, followLinks, streams) },
)

private fun openByOs(
    path: Path,
    text: String,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val fd = openReadable(streams, ReadOpen(path, text, followLinks))
    return ChunkedSource(
        READ_CHUNK_BYTES,
        readOnce = { chunk, size -> readOnce(fd, chunk, size, path) },
        readInfo = { osCall(path) { Os.fstat(fd) }.toFileInfo() },
        onClose = { osCall(path) { Os.close(fd) } },
    )
}

/**
 * [openFileSource] through java.nio, which has no open that refuses a FIFO without waiting, so the type is looked up
 * first; a link at the last name not followed fails as the open would. A channel has no stat of its own, so the
 * source's info is read by path again and describes whatever is at the path by then.
 */
private fun openByNio(
    path: Path,
    nio: JavaPath,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val type = nioFileInfo(nio, followLinks).type
    if (type == FileType.Symlink) throw ErrnoException("open", OsConstants.ELOOP).typed(path)
    if (!type.isReadable(streams)) throw NotRegularFileFailure(type)
    val channel = FileChannel.open(nio, StandardOpenOption.READ, *linkOptions(followLinks))
    return ChunkedSource(
        READ_CHUNK_BYTES,
        readOnce = { chunk, size -> channel.read(ByteBuffer.wrap(chunk, 0, size)).coerceAtLeast(0) },
        readInfo = { nioFileInfo(nio, followLinks) },
        onClose = { channel.close() },
    )
}

/**
 * One read open of [path], named [text], a link at its last name followed when [followLinks]. It cannot switch waiting
 * back on: `Os.fcntlInt` is API 30+, and Linux ignores the non-blocking flag on a regular file anyway.
 */
private class ReadOpen(
    private val path: Path,
    private val text: String,
    private val followLinks: Boolean,
) : DescriptorCalls<FileDescriptor> {
    override fun open(nonBlocking: Boolean): Opened<FileDescriptor> {
        val noFollow = if (followLinks) 0 else OsConstants.O_NOFOLLOW
        val waiting = if (nonBlocking) OsConstants.O_NONBLOCK else 0
        // OsConstants names O_CLOEXEC only from API 27.
        val flags = OsConstants.O_RDONLY or OpenFlag.CLOEXEC.bit or noFollow or waiting
        return try {
            Opened.Fd(Os.open(text, flags, 0))
        } catch (e: ErrnoException) {
            Opened.Failed(e.errno)
        }
    }

    override fun typeThere(): FileType? = typeOrNull(path, followLinks)

    override fun typeOf(fd: FileDescriptor): FileType = fileTypeOfMode(osCall(path) { Os.fstat(fd) }.st_mode)

    override fun unblock(fd: FileDescriptor): Exception? = null

    override fun close(fd: FileDescriptor) = closeQuietly(fd)

    // Os.open throws ErrnoException("open", errno), whose message this one repeats.
    override fun failure(errno: Int): Exception = ErrnoException("open", errno).typed(path)
}

internal fun closeQuietly(fd: FileDescriptor) {
    try {
        Os.close(fd)
    } catch (_: ErrnoException) {
    }
}

/** Up to [size] bytes from [fd] into the start of [chunk]: how many, 0 at the end; throws why it could not read. */
private fun readOnce(
    fd: FileDescriptor,
    chunk: ByteArray,
    size: Int,
    path: Path,
): Int {
    while (true) {
        try {
            return Os.read(fd, chunk, 0, size)
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.EINTR) throw e.typed(path)
        }
    }
}
