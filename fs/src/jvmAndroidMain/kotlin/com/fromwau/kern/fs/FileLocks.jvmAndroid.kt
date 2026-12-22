package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.nio.channels.OverlappingFileLockException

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
    (val opened = channel, val reach, val key) = try {
        openReached(lockFile, followLinks, permissions, newMode, OpenedFor.Locking)
    } catch (e: Exception) {
        return OsLock.NotOpened(e)
    }
    // Before the lock is taken, which closing any other descriptor of the file would drop.
    reach.close()
    val outcome = try {
        when {
            // Deleted again while it was opened by its name, so another claimant is at work on it.
            key == null -> OsLock.Busy(holderPid = null)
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
    return OsLock.Held(key) { opened.close() }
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
