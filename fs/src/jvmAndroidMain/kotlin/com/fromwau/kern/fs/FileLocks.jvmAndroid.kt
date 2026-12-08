package com.fromwau.kern.fs

import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import kotlinx.io.files.Path

/**
 * `FileChannel` locks are fcntl-based on Linux, the same primitive the posix actual uses, so a JVM holder and
 * a native one contend with each other rather than passing straight through.
 *
 * `tryLock`, one try, not the blocking `lock()`: [withLock] promises a bounded wait, and `lock()` waits for a
 * holder forever. A guarantee that holds on only one runtime is worse than none.
 *
 * The descriptor is opened and closed inside the caller's in-process gate, which is load-bearing rather than
 * tidy. Closing any descriptor to a file drops every lock this process holds on it, so a descriptor opened
 * before the gate and closed after it would destroy another thread's lock while that thread was still inside
 * its critical section, and silently, since `FileLock.isValid` stays true.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock {
    // Java cannot ask a channel for its file key, so the path's is read before the open: should the file be deleted
    // between the open and the lock, the path names another key or none once the lock is held. A missing file is made
    // first, so that there is a key to read.
    val before: Any?
    val opened = try {
        if (keyAt(lockFile) == NoFile) openChannel(lockFile, permissions, newMode).close()
        before = keyAt(lockFile)
        openChannel(lockFile, permissions, newMode)
    } catch (e: Exception) {
        return OsLock.NotOpened(e)
    }
    val outcome = try {
        when {
            // Deleted again between the two opens, so another claimant is at work on it.
            before == NoFile -> OsLock.Busy(holderPid = null)
            // A null tryLock means another process holds it. java.nio exposes no F_GETLK, so it cannot be named.
            opened.tryLock() != null -> null
            else -> OsLock.Busy(holderPid = null)
        }
    } catch (_: OverlappingFileLockException) {
        // This JVM already holds it, under a spelling of the file that passed the in-process gate.
        OsLock.Busy(holderPid = currentProcessId())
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
    return OsLock.Held(before) { opened.close() }
}

// NIO, not RandomAccessFile, opens with FILE_SHARE_DELETE on Windows, and the lock file is deleted while held.
private fun openChannel(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): FileChannel = openWithMode(lockFile, permissions, newMode) { creation ->
    FileChannel.open(
        Paths.get(lockFile.toString()),
        setOf(StandardOpenOption.READ, StandardOpenOption.WRITE, StandardOpenOption.CREATE),
        *creation,
    )
}

internal actual fun fileKeyOrNull(path: Path): Any? = try {
    keyAt(path).takeUnless { it == NoFile }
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
