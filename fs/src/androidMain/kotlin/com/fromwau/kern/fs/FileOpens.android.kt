package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.path.Path
import java.io.Closeable
import java.io.FileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.AccessMode
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path as JavaPath
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.time.Instant
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource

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

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink {
    val use = if (append) OpenedFor.WritingAtEnd else OpenedFor.Writing
    (val channel, val reach) = openReached(path, followLinks, permissions, newMode, use)
    try {
        // Emptied only once its mode is set, so a mode that cannot be set leaves the content as it was.
        if (!append) channel.truncate(0)
    } catch (e: Exception) {
        reach.close()
        channel.close()
        throw e
    }
    return ReachedSink(reach, Channels.newOutputStream(channel).asSink())
}

internal actual fun checkWritable(path: Path) {
    val nio = path.toNio()
    if (isOnFuse(nio)) return openFileSink(path, append = true).close()
    nio.fileSystem.provider().checkAccess(nio, AccessMode.WRITE)
}

/** Whether [path] is on a FUSE file system, whose store type Linux reports as `fuse` or `fuse.<name>`. */
private fun isOnFuse(path: java.nio.file.Path): Boolean = try {
    Files.getFileStore(path).type().startsWith("fuse")
} catch (_: Exception) {
    false
}

private class ReachedSink(
    private val reach: FileReach,
    private val sink: RawSink,
) : FileSink,
    RawSink by sink {
    override fun setModifiedTime(time: Instant) = reach.setModifiedTime(time)

    override fun permissionBits(): Int? = reach.permissionBits()

    override fun setPermissions(bits: Int) = reach.setPermissions(bits)

    override fun info(): FileInfo = reach.info()

    override fun close() = reach.use { sink.close() }
}

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    (val channel, val reach) = openReached(path, followLinks = false, permissions, newMode, OpenedFor.Creating)
    return ChannelFile(reach, channel)
}

private class ChannelFile(
    private val reach: FileReach,
    private var channel: FileChannel,
) : HeldFile {
    override fun moveTo(target: Path) {
        renameOver(reach.path, target)
        reach.path = target
    }

    override fun setPermissions(bits: Int) = reach.setPermissions(bits)

    override fun permissionBits(): Int? = reach.permissionBits()

    override fun sink(): RawSink = object : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ) {
            val buffer = ByteBuffer.wrap(bytes, offset, length)
            while (buffer.hasRemaining()) channel.write(buffer)
        }
    }.asSink()

    override fun source(): RawSource = object : InputStream() {
        private var position = 0L

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ): Int {
            if (length == 0) return 0
            val count = channel.read(ByteBuffer.wrap(bytes, offset, length), position)
            if (count > 0) position += count
            return count
        }
    }.asSource()

    override fun setModifiedTime(time: Instant) = reach.setModifiedTime(time)

    override fun sync() = channel.force(true)

    override fun keepForReading() {
        val reading = try {
            openForReading()
        } catch (_: AccessDeniedException) {
            reach.named { at -> withOwnerRead(at, open = ::openForReading) }
        }
        channel.close()
        channel = reading
    }

    private fun openForReading(): FileChannel =
        FileChannel.open(reach.path.toNio(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

    override fun info(): FileInfo = reach.info()

    override fun close() = reach.use { channel.close() }
}

/**
 * Runs [open] while [path]'s owner may read it, then puts its mode back through [setMode], for a file given a mode that
 * lets its owner write but not read it. Throws why the mode could not be put back, what [open] opened closed.
 */
internal fun <T : Closeable> withOwnerRead(
    path: Path,
    setMode: (Path, Int) -> Unit = ::setFilePermissions,
    open: () -> T,
): T {
    val mode = permissionBits(path) ?: return open()
    setMode(path, mode or OWNER_READ)
    val opened = try {
        open()
    } catch (e: Exception) {
        setMode(path, mode)
        throw e
    }
    try {
        setMode(path, mode)
    } catch (e: Exception) {
        opened.close()
        throw e
    }
    return opened
}
