package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import platform.posix.EACCES
import platform.posix.EAGAIN
import platform.posix.EINTR
import platform.posix.F_GETLK
import platform.posix.F_SETLK
import platform.posix.F_UNLCK
import platform.posix.F_WRLCK
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_NONBLOCK
import platform.posix.O_RDWR
import platform.posix.SEEK_SET
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.flock
import platform.posix.fstat
import platform.posix.stat
import platform.posix.nanosleep
import platform.posix.timespec

private const val MILLIS_PER_SECOND = 1000L

private const val NANOS_PER_MILLI = 1_000_000L

/**
 * `fcntl`, the same primitive the JVM's `FileChannel.lock` uses, so a native holder and a JVM one contend with
 * each other. `flock` would not: it is a separate, non-interacting lock table on Linux, so a native `flock`
 * would silently ignore a JVM lock and both holders would proceed.
 *
 * `F_SETLK`, one try, rather than `F_SETLKW`: a blocking wait turns a live but stalled holder into a caller that
 * hangs with no output and no deadline. The caller retries within its own bound and names the holder instead.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock = tryOsLockAt(Opening(lockFile), permissions, newMode)

/** [tryOsLock] of the lock file [opening] names. */
@OptIn(ExperimentalForeignApi::class)
internal fun tryOsLockAt(
    opening: Opening,
    permissions: Int?,
    newMode: Int,
): OsLock {
    val lockFile = opening.path
    // O_NONBLOCK: opening a FIFO put at the path waits for no other end; a regular file ignores it.
    val flags = O_RDWR or O_CREAT or opening.noFollow or O_CLOEXEC or O_NONBLOCK
    val descriptor = try {
        openWithMode(lockFile, permissions, newMode) { creationMode ->
            val opened = openAt(opening.folder, opening.name, flags, creationMode)
            if (opened < 0) throw errnoFailure(about = lockFile)
            opened
        }
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }

    val outcome = memScoped {
        val request = alloc<flock>()
        request.requestWriteLock()
        when {
            retryingInterrupted { fcntl(descriptor, F_SETLK, request.ptr) } != -1 -> null
            // EACCES and EAGAIN mean another process holds it; anything else is a failure.
            errno != EACCES && errno != EAGAIN -> OsLock.Failed(errnoFailure(about = lockFile))
            else -> OsLock.Busy(holderPid(descriptor, request))
        }
    }
    if (outcome != null) {
        close(descriptor)
        return outcome
    }
    // The open descriptor's own inode, so a file put at the path between the open and this cannot be taken for it.
    val key = memScoped {
        val info = alloc<stat>()
        if (fstat(descriptor, info.ptr) == 0) info.key() else null
    }
    return OsLock.Held(key, keyNow = opening::keyThere) {
        if (close(descriptor) != 0) throw errnoFailure(about = lockFile)
    }
}

/** What tells the file [Opening] names from any other, a link followed only when the open would follow it. */
@OptIn(ExperimentalForeignApi::class)
private fun Opening.keyThere(): Any? = memScoped {
    val info = alloc<stat>()
    val found = if (followLinks) stat(path.toString(), info.ptr) else statusAt(folder, name, info.ptr)
    if (found == 0) info.key() else null
}

@OptIn(ExperimentalForeignApi::class)
internal actual fun fileKeyOrNull(path: Path): Any? = memScoped {
    val info = alloc<stat>()
    if (stat(path.toString(), info.ptr) == 0) info.key() else null
}

// nanosleep leaves the time still to sleep when a signal cuts it short, so the pause goes on for just that long.
@OptIn(ExperimentalForeignApi::class)
internal actual fun sleepMillis(millis: Long): Boolean = memScoped {
    val asked = alloc<timespec>()
    val left = alloc<timespec>()
    asked.tv_sec = (millis / MILLIS_PER_SECOND).convert()
    asked.tv_nsec = (millis % MILLIS_PER_SECOND * NANOS_PER_MILLI).convert()
    while (nanosleep(asked.ptr, left.ptr) != 0 && errno == EINTR) {
        asked.tv_sec = left.tv_sec
        asked.tv_nsec = left.tv_nsec
    }
    true
}

/** Whoever the kernel says holds the lock, or null when it went away between the attempt and the question. */
@OptIn(ExperimentalForeignApi::class)
private fun holderPid(descriptor: Int, request: flock): Long? {
    request.requestWriteLock()
    val answered = retryingInterrupted { fcntl(descriptor, F_GETLK, request.ptr) } != -1
    return if (answered && request.l_type.toInt() != F_UNLCK) request.l_pid.toLong() else null
}

@OptIn(ExperimentalForeignApi::class)
private fun flock.requestWriteLock() {
    l_type = F_WRLCK.convert()
    l_whence = SEEK_SET.convert()
    l_start = 0
    l_len = 0 // 0 reaches end of file, so the whole file
}
