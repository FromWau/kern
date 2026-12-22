package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import java.nio.file.Path as JavaPath

private const val OPEN_ATTEMPTS = 4

internal actual fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = openAppendFile(path, permissions, newMode, onOpened = {})

// Java cannot ask an open channel for its file key, so the path's key is read on both sides of the open; [onOpened]
// runs between the open and the second read.
internal fun openAppendFile(
    path: Path,
    permissions: Int?,
    newMode: Int = NEW_FILE_MODE,
    procFolder: JavaPath = Paths.get(PROC_DESCRIPTORS),
    onOpened: () -> Unit,
): Result<AppendFile, FileError> = try {
    Ok(openAppendChannel(path, path, followLinks = true, permissions, newMode, procFolder, onOpened))
} catch (e: Exception) {
    Err(writeFailed(path, e))
}

/**
 * The file [path] opened for appending where it is reached now, [at], a link there followed only with [followLinks];
 * throws why it could not be. [at] is not used once this returns.
 */
internal fun openAppendChannel(
    at: Path,
    path: Path,
    followLinks: Boolean,
    permissions: Int?,
    newMode: Int,
    procFolder: JavaPath = Paths.get(PROC_DESCRIPTORS),
    onOpened: () -> Unit = {},
): AppendFile {
    val options = setOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND) +
        linkOptions(followLinks)
    // Created first with its mode, so the open the keys are read around makes nothing.
    Files.newByteChannel(
        at.toNio(),
        options,
        *creationAttributes(permissions ?: newMode),
    ).close()
    repeat(OPEN_ATTEMPTS) {
        val before = keyAt(at, followLinks)
        val out = FileChannel.open(at.toNio(), options)
        val after = try {
            onOpened()
            keyAt(at, followLinks)
        } catch (e: Exception) {
            out.close()
            throw e
        }
        val kept = after is PathKey.Found && after == before
        if (kept && (permissions == null || out.givenPermissions(at, followLinks, permissions))) {
            return ChannelAppendFile(path, out, after.key, procFolder)
        }
        // Created, moved or deleted around the open: the channel may hold a file the path no longer names.
        out.close()
    }
    throw IOException("replaced while it was being opened")
}

private class ChannelAppendFile(
    override val path: Path,
    private val out: FileChannel,
    private val opened: FileKey?,
    private val procFolder: JavaPath,
) : AppendFile {
    @Volatile
    private var closed = false

    // A write from a direct buffer is one system write; one from a heap array may be copied out in pieces.
    private var direct: ByteBuffer = ByteBuffer.allocateDirect(0)

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        if (direct.capacity() < bytes.size) direct = ByteBuffer.allocateDirect(bytes.size)
        // Android's Buffer methods return Buffer, not ByteBuffer, so these do not chain there.
        val buffer = direct
        buffer.clear()
        buffer.put(bytes)
        buffer.flip()
        val unwritten = try {
            uninterrupted {
                writeEvery(
                    bytes.size,
                    path,
                    writeOnce = { _, _ -> out.write(buffer).toLong() },
                    // The channel throws rather than answer a failed write.
                    failed = { null },
                )
            }
        } catch (e: Exception) {
            Unwritten(buffer.position().toLong(), e)
        }
        return if (unwritten == null) Ok(Unit) else Err(appendFailed(path, unwritten.failure, unwritten.written))
    }

    override fun finish(): EmptyResult<FileError> {
        if (closed) return Err(FileError.Closed(path))
        closed = true
        val syncFailure = try {
            uninterrupted { out.force(true) }
            null
        } catch (e: Exception) {
            e
        }
        val closeFailure = try {
            out.close()
            null
        } catch (e: Exception) {
            e
        }
        val failure = syncFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    // The descriptor's link under /proc/self/fd, found once, since the number stays this channel's until it closes.
    private var descriptorLink: JavaPath? = null

    override fun state(): Result<AppendState, FileError> {
        if (closed) return Ok(AppendState.Closed)
        val now = try {
            keyAt(path)
        } catch (e: Exception) {
            // java.nio throws a plain FileSystemException for ENOTDIR, so kern's own lookup decides missing or refused.
            when (val looked = path.metadata()) {
                is Result.Error -> if (looked.error is FileError.NotFound) PathKey.Missing else return looked
                is Result.Success -> return Err(inaccessible(path, e))
            }
        }
        if (opened == null) return Ok(if (now == PathKey.Missing) AppendState.Unknown else AppendState.Same)
        val deleted = linkCount(opened)?.let { it == 0 }
        return Ok(appendStateOf(deleted, keyAtPath = (now as? PathKey.Found)?.key, opened))
    }

    // The descriptor's entry under /dev/fd where there is no /proc, as on macOS: it describes the open file, but
    // opening it shares this channel's offset and write-only mode, so it is never read through.
    private var describingLink: JavaPath? = null

    /** How many names the open file has, read through its descriptor; null where neither folder lists it. */
    private fun linkCount(key: FileKey): Int? = try {
        (descriptor(key) ?: describingDescriptor(key))?.let { Files.getAttribute(it, "unix:nlink") as? Int }
    } catch (_: Exception) {
        null
    }

    private fun describingDescriptor(key: FileKey): JavaPath? {
        val link = describingLink?.takeIf { keyOrNull(it) == key } ?: findDescriptor(key, Paths.get("/dev/fd"))
        describingLink = link
        return link
    }

    /**
     * The open file's descriptor under `/proc/self/fd`, which reaches the file itself even once deleted, or null
     * without `/proc`. Java hides a channel's descriptor number, so it is found by its file key, which no other file
     * can have while this one is open.
     */
    private fun descriptor(key: FileKey): JavaPath? {
        val link = descriptorLink?.takeIf { keyOrNull(it) == key } ?: findDescriptor(key, procFolder)
        descriptorLink = link
        return link
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed) return Err(FileError.Closed(path))
        // Without /proc the path is read instead, which names the open file wherever state() answers Same.
        val source = opened?.let { descriptor(it) } ?: path.toNio()
        return try {
            Files.newByteChannel(source).use { file ->
                val length = file.size()
                if (length <= 0L) return Ok(null)
                val last = ByteBuffer.allocate(1)
                val read = file.position(length - 1).read(last)
                Ok(if (read == 1) last.get(0) else null)
            }
        } catch (e: Exception) {
            Err(inaccessible(path, e))
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            out.close()
        } catch (_: Exception) {
            // Nothing is left to do with a channel that will not close.
        }
    }
}

/**
 * Runs [block] with this thread's interrupt put aside and set again after: a channel closes itself on an interrupt, and
 * an append file closed that way would refuse every later append.
 */
private inline fun <T> uninterrupted(block: () -> T): T {
    val interrupted = Thread.interrupted()
    try {
        return block()
    } finally {
        if (interrupted) Thread.currentThread().interrupt()
    }
}

/** The link in [folder] of a descriptor that holds the file [key] tells, other than [besides]; null without one. */
internal fun findDescriptor(
    key: FileKey,
    folder: JavaPath,
    besides: Int? = null,
): JavaPath? = try {
    Files.newDirectoryStream(folder).use { links ->
        links.firstOrNull { it.fileName.toString() != "$besides" && keyOrNull(it) == key }
    }
} catch (_: Exception) {
    null
}

// A descriptor closed meanwhile, or one with nothing to read, such as a socket, has no key.
internal fun keyOrNull(path: JavaPath): FileKey? = try {
    (nioKeyAt(path) as? PathKey.Found)?.key
} catch (_: Exception) {
    null
}

/** What [keyAt] finds at a path. */
internal sealed interface PathKey {
    data class Found(val key: FileKey) : PathKey

    /** Nothing is at the path. */
    data object Missing : PathKey
}

/**
 * The key of the file at [path], a link at it followed only with [followLinks]; throws why it could not be read, unless
 * nothing is there.
 */
internal fun keyAt(
    path: Path,
    followLinks: Boolean = true,
): PathKey = nioKeyAt(path.toNio(), followLinks)
