package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import kotlinx.io.Buffer
import kotlinx.io.files.Path

// OsConstants names it only from API 27; the value is Linux's own on every CPU Android runs on.
private const val O_CLOEXEC = 0x80000

private const val READ_CHUNK_BYTES = 8192

/**
 * Opens [path] for reading as Linux native does, so [FileSource.info] describes the open file itself. Without
 * [streams] the open never waits on a FIFO; Linux ignores the non-blocking flag that leaves on a regular file.
 */
internal actual fun openFileSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    if (streams) {
        // Looked at first, so a waiting open never reaches a socket or a block device.
        val type = typeOrNull(path, followLinks)
        if (type != null && !type.isReadable(streams)) throw NotRegularFileFailure(type)
    }
    val noFollow = if (followLinks) 0 else OsConstants.O_NOFOLLOW
    val waiting = if (streams) 0 else OsConstants.O_NONBLOCK
    val fd = try {
        Os.open(path.toString(), OsConstants.O_RDONLY or O_CLOEXEC or noFollow or waiting, 0)
    } catch (e: ErrnoException) {
        // An open for a device with nothing behind it, such as the terminal of a process that has none.
        if (e.errno == OsConstants.ENXIO) {
            val type = typeOrNull(path, followLinks) ?: FileType.Other
            if (!type.isReadable(streams)) throw NotRegularFileFailure(type)
        }
        throw e.typed(path)
    }
    val refusal = try {
        val type = fileTypeOfMode(Os.fstat(fd).st_mode)
        if (type.isReadable(streams)) null else NotRegularFileFailure(type)
    } catch (e: ErrnoException) {
        e.typed(path)
    }
    if (refusal != null) {
        closeQuietly(fd)
        throw refusal
    }
    return DescriptorSource(path, fd)
}

/** What is at [path], a link followed only when [followLinks]; null when it cannot be looked up. */
private fun typeOrNull(
    path: Path,
    followLinks: Boolean,
): FileType? = try {
    fileTypeOfMode(if (followLinks) Os.stat(path.toString()).st_mode else Os.lstat(path.toString()).st_mode)
} catch (_: ErrnoException) {
    null
}

private fun closeQuietly(fd: FileDescriptor) {
    try {
        Os.close(fd)
    } catch (_: ErrnoException) {
    }
}

/** A source reading straight from [fd], open on [path], whose info is read from the open file itself. */
private class DescriptorSource(
    private val path: Path,
    private val fd: FileDescriptor,
) : FileSource {
    private var closed = false

    override fun info(): FileInfo = osCall(path) { Os.fstat(fd) }.toFileInfo()

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount: $byteCount" }
        check(!closed) { "closed" }
        if (byteCount == 0L) return 0L
        val chunk = ByteArray(minOf(byteCount, READ_CHUNK_BYTES.toLong()).toInt())
        var count: Int
        do {
            count = try {
                Os.read(fd, chunk, 0, chunk.size)
            } catch (e: ErrnoException) {
                if (e.errno != OsConstants.EINTR) throw e.typed(path)
                -1
            }
        } while (count < 0)
        if (count == 0) return -1L
        sink.write(chunk, 0, count)
        return count.toLong()
    }

    override fun close() {
        if (closed) return
        closed = true
        osCall(path) { Os.close(fd) }
    }
}
