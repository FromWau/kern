package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.ffm.OpenFlag
import java.io.FileDescriptor
import kotlinx.io.files.Path

// Os.rename says why it failed by errno, where java.nio leaves a rename refused as busy untyped.
internal actual fun renameOver(
    from: Path,
    to: Path,
) {
    osCall(from) { Os.rename(from.toString(), to.toString()) }
}

/**
 * Opens [path] for reading as Linux native does, so [FileSource.info] describes the open file itself. Without
 * [streams] the open never waits on a FIFO; Linux ignores the non-blocking flag that leaves on a regular file.
 */
internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    val fd = openReadable(streams, ReadOpen(path, followLinks))
    return ChunkedSource(
        READ_CHUNK_BYTES,
        readOnce = { chunk, size -> readOnce(fd, chunk, size, path) },
        readInfo = { osCall(path) { Os.fstat(fd) }.toFileInfo() },
        onClose = { osCall(path) { Os.close(fd) } },
    )
}

/**
 * One read open of [path], a link at its last name followed when [followLinks]. It cannot switch waiting back on:
 * `Os.fcntlInt` is API 30+, and Linux ignores the non-blocking flag on a regular file anyway.
 */
private class ReadOpen(
    private val path: Path,
    private val followLinks: Boolean,
) : DescriptorCalls<FileDescriptor> {
    override fun open(nonBlocking: Boolean): Opened<FileDescriptor> {
        val noFollow = if (followLinks) 0 else OsConstants.O_NOFOLLOW
        val waiting = if (nonBlocking) OsConstants.O_NONBLOCK else 0
        // OsConstants names O_CLOEXEC only from API 27.
        val flags = OsConstants.O_RDONLY or OpenFlag.CLOEXEC.bit or noFollow or waiting
        return try {
            Opened.Fd(Os.open(path.toString(), flags, 0))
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
