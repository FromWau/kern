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
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock = tryOsLock(target.path, permissions, newMode, target.followLinks).renamed(from = target.path, to = lockFile)

/** This answer with its failure as the same one met at [to], where it names [from]. */
internal fun OsLock.renamed(
    from: Path,
    to: Path,
): OsLock = when (this) {
    is OsLock.Held, is OsLock.Busy -> this
    is OsLock.NotOpened -> OsLock.NotOpened(failure.renamed(from, to))
    is OsLock.Failed -> OsLock.Failed(failure.renamed(from, to))
}

/** [tryOsLock], a link at [lockFile] followed only with [followLinks]. */
internal fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
    followLinks: Boolean,
    steps: OpenSteps = OpenSteps(),
): OsLock {
    (val opened = channel, val reach, val key) = try {
        openLockFile(lockFile, permissions, newMode, followLinks, steps)
    } catch (_: ReplacedMeanwhile) {
        // Other claimants keep deleting it and making it again.
        return OsLock.Busy(holderPid = null)
    } catch (e: Exception) {
        return OsLock.NotOpened(e)
    }
    // Before the lock is taken, which closing any other descriptor of the file would drop.
    reach.close()
    // Made ahead: on a full heap it could not be made once the lock is taken.
    val held = OsLock.Held(key) { opened.close() }
    val outcome = try {
        when {
            // Deleted again while it was opened by its name, so another claimant is at work on it.
            key == null -> OsLock.Busy(holderPid = null)
            opened.tryLock() != null -> held
            // Another process holds it, so opening and closing the file once more drops no lock of this one.
            else -> OsLock.Busy(holderPidOf(lockFile, key, followLinks))
        }
    } catch (_: OverlappingFileLockException) {
        // This JVM already holds it, under a spelling of the file that passed the in-process gate.
        OsLock.Busy(holderPid = currentProcessIdOrNull())
    } catch (e: Exception) {
        OsLock.Failed(e)
    } catch (e: Error) {
        // Such as a full heap once the lock is taken, which no one but this could let go.
        opened.close()
        throw e
    }
    if (outcome !== held) {
        try {
            opened.close()
        } catch (_: Exception) {
            // No lock was taken, so a close that fails leaves nothing held.
        }
    }
    return outcome
}

/**
 * The process that holds the lock on [lockFile], a link there followed only with [followLinks], or null where the
 * system names none or the file is no longer the one [key] tells.
 */
internal expect fun holderPidOf(
    lockFile: Path,
    key: FileKey,
    followLinks: Boolean,
): Long?

/** [lockFile] opened to be locked, again while it is replaced; throws [ReplacedMeanwhile] when that keeps happening. */
private fun openLockFile(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
    followLinks: Boolean,
    steps: OpenSteps,
): Reached {
    repeat(OPEN_ATTEMPTS) {
        try {
            return openReached(lockFile, followLinks, permissions, newMode, OpenedFor.Locking, steps)
        } catch (_: ReplacedMeanwhile) {
            // Looked at anew.
        }
    }
    throw ReplacedMeanwhile(lockFile)
}

public actual fun fileKeyOrNull(path: Path): FileKey? = fileKeyOrNull(path, followLinks = true)

internal actual fun fileKeyAt(path: Path): FileKey? = try {
    (keyAt(path) as? PathKey.Found)?.key
} catch (_: UnsupportedOperationException) {
    // Windows has no `unix` view of a file, which the key is read from.
    null
}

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
