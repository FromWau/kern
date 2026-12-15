package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.RawSink
import kotlinx.io.RawSource
import kotlinx.io.asSink
import kotlinx.io.asSource
import com.fromwau.kern.path.Path
import kotlin.time.Instant
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.AccessMode
import java.nio.file.Files
import java.nio.file.AccessDeniedException
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileAttribute

/**
 * Throws [NotRegularFileFailure] for anything at [path] but a regular file or a link the open refuses itself. Java has
 * no open that refuses a FIFO without waiting for the other end, so the type is looked up first.
 */
private fun refuseNotRegular(
    path: Path,
    followLinks: Boolean,
) {
    val type = typeOrNull(path, followLinks) ?: return
    if (type == FileType.Symlink || type.isReadable(streams = false)) return
    throw NotRegularFileFailure(type)
}

/** The option that keeps an open from following a link at the last name, when it may not. */
internal fun linkOptions(followLinks: Boolean): Array<LinkOption> =
    if (followLinks) emptyArray() else arrayOf(LinkOption.NOFOLLOW_LINKS)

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
        Files.newByteChannel(path.toNio(), options, *creation)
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
        FileChannel.open(path.toNio(), options, *creation)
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
): T = open(creationAttributes(permissions ?: newMode)).withPermissionsAt(path, permissions)

/** [withPermissions] set by [path], which names this file just opened, as [openWithMode] sets them. */
internal fun <T : Closeable> T.withPermissionsAt(
    path: Path,
    permissions: Int?,
): T = withPermissions(
    permissions,
    setMode = { _, bits ->
        try {
            setFilePermissions(path, bits)
            null
        } catch (e: Exception) {
            e
        }
    },
    close = { it.close() },
)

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
        renameOver(path, target)
        path = target
    }

    override fun setPermissions(bits: Int) = setFilePermissions(path, bits)

    override fun permissionBits(): Int? = permissionBits(path)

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
            withOwnerRead(path, open = ::openForReading)
        }
        channel.close()
        channel = reading
    }

    private fun openForReading(): FileChannel =
        FileChannel.open(path.toNio(), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)

    // Read by the held file's own name, the temp it was created as or the name it was moved to.
    override fun info(): FileInfo = fileInfoAt(path)

    override fun close() = channel.close()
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
