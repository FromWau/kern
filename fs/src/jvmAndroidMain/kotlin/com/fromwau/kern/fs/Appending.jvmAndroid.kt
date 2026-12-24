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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.nio.file.Path as JavaPath

internal actual fun openAppendFile(
    path: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): Result<AppendFile, FileError> = openAppendFile(path, target, permissions, newMode, onOpened = {})

// The path is looked at again after the open, to tell a file rotated meanwhile; [onOpened] runs between the two.
internal fun openAppendFile(
    path: Path,
    target: WriteTarget = WriteTarget(path, followLinks = true),
    permissions: Int?,
    newMode: Int = NEW_FILE_MODE,
    procFolder: JavaPath = Paths.get(PROC_DESCRIPTORS),
    steps: OpenSteps = OpenSteps(),
    onOpened: () -> Unit,
): Result<AppendFile, FileError> = try {
    Ok(openAppendChannel(target.path, path, target.followLinks, permissions, newMode, procFolder, steps, onOpened))
} catch (e: Exception) {
    Err(writeFailed(path, e.renamed(from = target.path, to = path)))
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
    steps: OpenSteps = OpenSteps(),
    onOpened: () -> Unit = {},
): AppendFile {
    repeat(OPEN_ATTEMPTS) {
        (val out = channel, val reach, val key) = try {
            openReached(at, followLinks, permissions, newMode, OpenedFor.Appending, steps)
        } catch (_: ReplacedMeanwhile) {
            return@repeat
        }
        val named = try {
            onOpened()
            keyAt(at, followLinks)
        } catch (e: Exception) {
            reach.close()
            out.close()
            throw e
        }
        if (key != null && named == PathKey.Found(key)) return ChannelAppendFile(path, out, reach, key, procFolder)
        // Moved or deleted around the open: the channel may hold a file the path no longer names.
        reach.close()
        out.close()
    }
    throw IOException("replaced while it was being opened")
}

private class ChannelAppendFile(
    override val path: Path,
    private val out: FileChannel,
    // Kept for as long as the file is open, since Java hides the number of a channel's own descriptor.
    private val reach: FileReach,
    private val opened: FileKey?,
    private val procFolder: JavaPath,
) : AppendFile, AccessedFile {
    private val closed = AtomicBoolean(false)

    override fun readAccess(): FileAccess? = ofOpenFile {
        reach.permissionBits()?.let { FileAccess(Permissions(it), reach.group(), reach.accessList()) }
    }

    override fun changeGroup(group: Int): Boolean = ofOpenFile { reach.setGroup(group) } != null

    override fun changePermissions(bits: Int) {
        val _ = ofOpenFile { reach.setPermissions(bits) }
    }

    /** What [call] answers of the open file; null once it is closed, or when the call fails. */
    private inline fun <T> ofOpenFile(call: () -> T): T? = try {
        if (closed.get()) null else call()
    } catch (_: Exception) {
        null
    }

    // A write from a direct buffer is one system write; one from a heap array may be copied out in pieces.
    private var direct: ByteBuffer = ByteBuffer.allocateDirect(0)

    override fun append(bytes: ByteArray): EmptyResult<FileError> {
        if (closed.get()) return Err(FileError.Closed(path))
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
        if (!closed.compareAndSet(false, true)) return Err(FileError.Closed(path))
        val syncFailure = try {
            uninterrupted { out.force(true) }
            null
        } catch (e: Exception) {
            e
        }
        reach.closeQuietly()
        val closeFailure = try {
            out.close()
            null
        } catch (e: Exception) {
            e
        }
        val failure = syncFailure ?: closeFailure ?: return Ok(Unit)
        return Err(writeFailed(path, failure))
    }

    // The descriptor's link under /proc/self/fd, found once, since the number stays this file's until it closes.
    private var descriptorLink: JavaPath? = null

    override fun state(): Result<AppendState, FileError> {
        if (closed.get()) return Ok(AppendState.Closed)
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
        val link = describingLink?.takeIf { keyOrNull(it) == key } ?: reachedIn(Paths.get("/dev/fd"), key)
        describingLink = link
        return link
    }

    /**
     * The open file's descriptor under `/proc/self/fd`, which reaches the file itself even once deleted, or null
     * without `/proc`.
     */
    private fun descriptor(key: FileKey): JavaPath? {
        val link = descriptorLink?.takeIf { keyOrNull(it) == key } ?: reachedIn(procFolder, key)
        descriptorLink = link
        return link
    }

    /**
     * The link in [folder] of a descriptor that has the open file. Where none is held, as without `/proc`, it is looked
     * for by [key], which no other file can have while this one is open. That asks what every descriptor of the process
     * holds, and waits for one on a mount that does not answer.
     */
    private fun reachedIn(
        folder: JavaPath,
        key: FileKey,
    ): JavaPath? {
        val number = reach.heldAs ?: return findDescriptor(key, folder)
        return folder.resolve("$number").takeIf { keyOrNull(it) == key }
    }

    override fun lastByte(): Result<Byte?, FileError> {
        if (closed.get()) return Err(FileError.Closed(path))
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
        if (!closed.compareAndSet(false, true)) return
        reach.closeQuietly()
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

private fun findDescriptor(
    key: FileKey,
    folder: JavaPath,
): JavaPath? = try {
    Files.newDirectoryStream(folder).use { links -> links.firstOrNull { keyOrNull(it) == key } }
} catch (_: Exception) {
    null
}

/** Called before each look at what a descriptor holds while it is set: one on a mount that does not answer waits. */
internal val testBeforeDescriptorLook = AtomicReference<((JavaPath) -> Unit)?>(null)

// A descriptor closed meanwhile, or one with nothing to read, such as a socket, has no key.
private fun keyOrNull(path: JavaPath): FileKey? = try {
    testBeforeDescriptorLook.get()?.invoke(path)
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
