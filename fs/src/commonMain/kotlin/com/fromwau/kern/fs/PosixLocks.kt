package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere

/**
 * [tryOsLock] of the lock file this names, by `fcntl`, the same primitive the JVM's `FileChannel.lock` uses, so a
 * native holder and a JVM one contend with each other. `flock` would not: it is a separate, non-interacting lock table
 * on Linux, so a native `flock` would silently ignore a JVM lock and both holders would proceed.
 *
 * One try rather than a blocking wait, which turns a live but stalled holder into a caller that hangs with no output
 * and no deadline. The caller retries within its own bound and names the holder instead.
 */
internal fun Opening.tryLock(
    permissions: Int?,
    newMode: Int,
): OsLock {
    // Without waiting: opening a FIFO put at the path waits for no other end; a regular file ignores it.
    val flags = with(calls.openFlags) { readWrite or create or closeOnExec or nonBlocking } or noFollow
    val descriptor = try {
        openWithMode(permissions, newMode) { creationMode ->
            val opened = calls.openAt(folder, name, flags, creationMode)
            if (opened < 0) throw failure(-opened)
            opened
        }
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }

    val locked = calls.tryLock(descriptor)
    if (locked < 0) {
        val refused = if (-locked in heldErrnos) {
            OsLock.Busy(calls.lockHolder(descriptor))
        } else {
            OsLock.Failed(failure(-locked))
        }
        calls.close(descriptor)
        return refused
    }
    // The open descriptor's own inode, so a file put at the path between the open and this cannot be taken for it.
    val key = calls.statusOf(descriptor).orNull()?.key
    // From the working directory the whole path is asked again, links that lead elsewhere by now included.
    val keyNow = if (isByPath) null else fun(): FileKey? = statusThere()?.key
    return OsLock.Held(key, keyNow = keyNow) { calls.closeOrThrow(descriptor, path) }
}

/** The errnos a lock another process holds is refused with. */
private val heldErrnos: Set<Int> = listOf(Errno.EACCES, Errno.EAGAIN).mapNotNullTo(HashSet()) { it.valueHere() }
