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
            // Another process holds it, and android.system.Os has no call that asks which.
            else -> OsLock.Busy(holderPid = null)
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
