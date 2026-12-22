package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption

/**
 * One `tryLock` on a `FileChannel`, which is fcntl-based on Linux as the posix actual is, so a JVM holder and a native
 * one contend. Never the blocking `lock()`, which waits forever and would break [withLock]'s bounded wait.
 *
 * The descriptor is opened and closed inside the caller's in-process gate: closing any descriptor to a file drops every
 * lock this process holds on it, so one closed outside would end another thread's lock while `FileLock.isValid` stays
 * true.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock = tryOsLock(lockFile, permissions, newMode, followLinks = true)

/** [tryOsLock], a link at [lockFile] followed only with [followLinks]. */
internal fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
    followLinks: Boolean,
): OsLock {
    // Java cannot ask a channel for its file key, so the path's is read before the open: should the file be deleted
    // between the open and the lock, the path names another key or none once the lock is held. A missing file is made
    // first, so that there is a key to read.
    val before: PathKey
    val opened = try {
        if (keyAt(lockFile, followLinks) == PathKey.Missing) {
            openChannel(lockFile, permissions, newMode, followLinks).close()
        }
        before = keyAt(lockFile, followLinks)
        openChannel(lockFile, permissions, newMode, followLinks)
    } catch (e: Exception) {
        return OsLock.NotOpened(e)
    }
    val outcome = try {
        when {
            // Deleted again between the two opens, so another claimant is at work on it.
            before == PathKey.Missing -> OsLock.Busy(holderPid = null)
            // A null tryLock means another process holds it. java.nio exposes no F_GETLK, so it cannot be named.
            opened.tryLock() != null -> null
            else -> OsLock.Busy(holderPid = null)
        }
    } catch (_: OverlappingFileLockException) {
        // This JVM already holds it, under a spelling of the file that passed the in-process gate.
        OsLock.Busy(holderPid = currentProcessIdOrNull())
    } catch (e: Exception) {
        OsLock.Failed(e)
    }
    if (outcome != null) {
        try {
            opened.close()
        } catch (_: Exception) {
            // No lock was taken, so a close that fails leaves nothing held.
        }
        return outcome
    }
    return OsLock.Held((before as? PathKey.Found)?.key) { opened.close() }
}

// NIO, not RandomAccessFile, opens with FILE_SHARE_DELETE on Windows, and the lock file is deleted while held.
private fun openChannel(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
    followLinks: Boolean,
): FileChannel {
    val options = setOf(StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE) +
        linkOptions(followLinks)
    val open = { FileChannel.open(lockFile.toNio(), options, *creationAttributes(permissions ?: newMode)) }
    if (permissions == null) return open()
    val opened = openReached(lockFile, followLinks, permissions, open)
    opened.reach.close()
    return opened.channel
}

public actual fun fileKeyOrNull(path: Path): FileKey? = fileKeyOrNull(path, followLinks = true)

/** [fileKeyOrNull], a link at [path] followed only with [followLinks]. */
internal fun fileKeyOrNull(
    path: Path,
    followLinks: Boolean,
): FileKey? = try {
    (keyAt(path, followLinks) as? PathKey.Found)?.key
} catch (_: Exception) {
    null
}

// Thread.sleep clears the interrupt as it throws, so it is set again for whoever asked this thread to stop.
internal actual fun sleepMillis(millis: Long): Boolean = try {
    Thread.sleep(millis)
    true
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
}

internal actual fun printToStandardError(text: String) {
    System.err.println(text)
}
