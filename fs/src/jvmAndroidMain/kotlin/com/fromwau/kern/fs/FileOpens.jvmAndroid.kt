package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlin.time.Instant
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AccessMode
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute

/**
 * [openFileSource] through java.nio, for a runtime fs cannot open a file on itself: its info is read from the path, so
 * a file replaced since the open fails it. java.nio rather than the FileInputStream kotlinx-io opens, whose refusal is
 * a FileNotFoundException of any cause.
 */
internal fun openPathSource(
    path: Path,
    followLinks: Boolean,
    streams: Boolean,
): FileSource {
    refuseNotRegular(path, followLinks, streams)
    // Java cannot look up an open stream, so its info comes from the path, whose key is read on both sides.
    val keyBeforeOpen = try {
        keyAt(path)
    } catch (_: Exception) {
        null
    }
    val options = linkOptions(followLinks)
    return PathSource(path, keyBeforeOpen, Files.newInputStream(Paths.get(path.toString()), *options).asSource())
}

/**
 * Throws [NotRegularFileFailure] for anything at [path] but a regular file, a link the open refuses itself, or with
 * [streams] a FIFO or a character device. Java has no open that refuses a FIFO without waiting for the other end, so
 * the type is looked up first.
 */
private fun refuseNotRegular(
    path: Path,
    followLinks: Boolean,
    streams: Boolean = false,
) {
    val type = typeOrNull(path, followLinks) ?: return
    if (type == FileType.Symlink || type.isReadable(streams)) return
    throw NotRegularFileFailure(type)
}

/** What is at [path], a link followed when [followLinks]; null when it cannot be looked up, which the open answers. */
private fun typeOrNull(
    path: Path,
    followLinks: Boolean,
): FileType? = try {
    if (followLinks) fileInfoAt(path).type else ownFileTypeAt(path)
} catch (_: Exception) {
    null
}

/** The option that keeps an open from following a link at the last name, when it may not. */
private fun linkOptions(followLinks: Boolean): Array<LinkOption> =
    if (followLinks) emptyArray() else arrayOf(LinkOption.NOFOLLOW_LINKS)

private class PathSource(
    private val path: Path,
    private val keyBeforeOpen: Any?,
    source: RawSource,
) : FileSource,
    RawSource by source {
    override fun info(): FileInfo {
        val info = fileInfoAt(path)
        when (keyAt(path)) {
            keyBeforeOpen -> {}
            NoFile -> throw NoSuchFileException(path.toString())
            else -> throw IOException("$path no longer names the file that was opened")
        }
        return info
    }
}

internal actual fun openFileSink(
    path: Path,
    append: Boolean,
    permissions: Int?,
    followLinks: Boolean,
    newMode: Int,
): FileSink {
    refuseNotRegular(path, followLinks)
    val options = setOfNotNull(
        StandardOpenOption.CREATE,
        StandardOpenOption.WRITE,
        StandardOpenOption.APPEND.takeIf { append },
    ) + linkOptions(followLinks)
    val channel = openWithMode(path, permissions, newMode) { creation ->
        Files.newByteChannel(Paths.get(path.toString()), options, *creation)
    }
    try {
        // Emptied only once its mode is set, so a mode that cannot be set leaves the content as it was.
        if (!append) channel.truncate(0)
    } catch (e: Exception) {
        channel.close()
        throw e
    }
    return PathSink(path, Channels.newOutputStream(channel).asSink())
}

internal actual fun checkWritable(path: Path) {
    val nio = Paths.get(path.toString())
    if (isOnFuse(nio)) return openFileSink(path, append = true).close()
    nio.fileSystem.provider().checkAccess(nio, AccessMode.WRITE)
}

/** Whether [path] is on a FUSE file system, whose store type Linux reports as `fuse` or `fuse.<name>`. */
private fun isOnFuse(path: java.nio.file.Path): Boolean = try {
    Files.getFileStore(path).type().startsWith("fuse")
} catch (_: Exception) {
    false
}

private class PathSink(
    private val path: Path,
    sink: RawSink,
) : FileSink,
    RawSink by sink {
    @OptIn(InternalKernApi::class)
    override fun setModifiedTime(time: Instant) = setLastModified(path, time)

    // A channel has no call of its own for these, so they go by the path, which this sink still holds.
    override fun permissionBits(): Int? = permissionBits(path)

    override fun setPermissions(bits: Int) = setFilePermissions(path, bits)

    override fun info(): FileInfo = fileInfoAt(path)
}

internal actual fun createHeldFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): HeldFile {
    val options = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE)
    val channel = openWithMode(path, permissions, newMode) { creation ->
        FileChannel.open(Paths.get(path.toString()), options, *creation)
    }
    return ChannelFile(path, channel)
}

/**
 * Runs [open] with the attributes a file it creates gets, [permissions] when given so it is never wider, else
 * [newMode], and then sets [permissions] on the file at [path] too, since the umask can narrow a new file's mode and
 * one already there has its own. Throws why the mode could not be set, the opened channel closed.
 */
internal inline fun <T : Closeable> openWithMode(
    path: Path,
    permissions: Int?,
    newMode: Int,
    open: (creation: Array<FileAttribute<*>>) -> T,
): T {
    val opened = open(creationAttributes(permissions ?: newMode))
    try {
        if (permissions != null) setFilePermissions(path, permissions)
    } catch (e: Exception) {
        opened.close()
        throw e
    }
    return opened
}

// Applied only to a file the open creates.
internal fun creationAttributes(permissions: Int?): Array<FileAttribute<*>> = if (permissions != null && hasPosixView) {
    arrayOf(createdWithMode(permissions))
} else {
    emptyArray()
}

private class ChannelFile(
    private var path: Path,
    private var channel: FileChannel,
) : HeldFile {
    override fun moveTo(target: Path) {
        SystemFileSystem.atomicMove(path, target)
        path = target
    }

    override fun setPermissions(bits: Int) = setFilePermissions(path, bits)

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

    // A channel has no call of its own for this, so it goes by the path, which this file still holds.
    @OptIn(InternalKernApi::class)
    override fun setModifiedTime(time: Instant) = setLastModified(path, time)

    override fun sync() = channel.force(true)

    override fun keepForReading() {
        val reading = try {
            openForReading()
        } catch (_: AccessDeniedException) {
            withOwnerRead(::openForReading)
        }
        channel.close()
        channel = reading
    }

    private fun openForReading(): FileChannel =
        FileChannel.open(Paths.get(path.toString()), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

    /**
     * Runs [open] while the file's owner may read it, then puts its mode back, for a file given a mode that lets its
     * owner write but not read it.
     */
    private fun <T> withOwnerRead(open: () -> T): T {
        val mode = permissionBits(path) ?: return open()
        setFilePermissions(path, mode or OWNER_READ)
        try {
            return open()
        } finally {
            setFilePermissions(path, mode)
        }
    }

    // Read by the held file's own name, the temp it was created as or the name it was moved to.
    override fun info(): FileInfo = fileInfoAt(path)

    override fun close() = channel.close()
}

internal actual fun renameOver(
    from: Path,
    to: Path,
) = SystemFileSystem.atomicMove(from, to)
