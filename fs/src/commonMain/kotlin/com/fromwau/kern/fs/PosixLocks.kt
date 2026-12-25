package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.valueHere
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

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
    // Before the open: this process has the file under another name, which the in-process gate does not see.
    if (statusThere()?.key?.let(::heldHere) != null) return busyHere()
    val descriptor = try {
        openWithMode(permissions, newMode, ::openLockFile)
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }
    // The open descriptor's own inode, so a file put at the path between the open and this cannot be taken for it.
    val key = calls.statusOf(descriptor).orNull()?.key
    val file = key?.let { enterOrHandOver(it, descriptor) ?: return busyHere() }
    val letGo = {
        try {
            calls.closeOrThrow(descriptor, path)
        } finally {
            file?.leave(calls)
        }
    }
    // From the working directory the whole path is asked again, links that lead elsewhere by now included.
    val keyNow = if (isByPath) null else fun(): FileKey? = statusThere()?.key
    // Made ahead: on a full heap it could not be made once the lock is taken.
    val held = OsLock.Held(key, keyNow = keyNow, release = letGo)
    val locked = calls.tryLock(descriptor)
    if (locked >= 0) return held
    val refused = if (-locked in heldErrnos) {
        OsLock.Busy(calls.lockHolder(descriptor))
    } else {
        OsLock.Failed(failure(-locked))
    }
    calls.close(descriptor)
    file?.leave(calls)
    return refused
}

private fun busyHere() = OsLock.Busy(currentProcessIdOrNull())

/** The lock file opened, made with [creationMode] where it is missing; throws why it could not be. */
private fun Opening.openLockFile(creationMode: Int): Int {
    // Without waiting: opening a FIFO put at the path waits for no other end; a regular file ignores it.
    val flags = with(calls.openFlags) { readWrite or create or closeOnExec or nonBlocking } or noFollow
    val opened = waitingOutLeases(
        leased = { it == -tryAgain && statusThere()?.type == FileType.Regular },
        open = { calls.openAt(folder, name, flags, creationMode) },
    )
    if (opened < 0) throw failure(-opened)
    return opened
}

private val tryAgain: Int = checkNotNull(Errno.EAGAIN.valueHere())

/** The errnos a lock another process holds is refused with. */
private val heldErrnos: Set<Int> = setOf(checkNotNull(Errno.EACCES.valueHere()), tryAgain)

/**
 * The lock files this process has open here. `fcntl` hands a process the lock it already holds, and drops it when the
 * process closes any descriptor of the file, so a second one is never locked, nor closed before the first is.
 */
@OptIn(ExperimentalAtomicApi::class)
private val heldFiles = AtomicReference<List<HeldLockFile>>(emptyList())

@OptIn(ExperimentalAtomicApi::class)
private fun heldHere(key: FileKey): HeldLockFile? = heldFiles.load().firstOrNull { it.key == key && it.isHeld }

/**
 * Enters the lock file [key] tells, or answers null where this process has it open already: [descriptor] is then
 * closed by whoever holds it.
 */
@OptIn(ExperimentalAtomicApi::class)
private fun enterOrHandOver(
    key: FileKey,
    descriptor: Int,
): HeldLockFile? {
    val entered = HeldLockFile(key)
    while (true) {
        val known = heldFiles.load()
        val holder = known.firstOrNull { it.key == key && it.isHeld }
        if (holder != null) {
            if (holder.takeOver(descriptor)) return null
        } else if (heldFiles.compareAndSet(known, known.filter { it.isHeld } + entered)) {
            return entered
        }
    }
}

/** A lock file this process has open, from before its lock is tried until it [leaves][leave]. */
@OptIn(ExperimentalAtomicApi::class)
private class HeldLockFile(val key: FileKey) {
    private val others = AtomicReference<Others>(Others.None)

    val isHeld: Boolean get() = others.load() != Others.Left

    /** Has [descriptor], another one of the file, closed once this leaves; false when it has left. */
    fun takeOver(descriptor: Int): Boolean {
        while (true) {
            val known = others.load()
            if (known == Others.Left) return false
            if (others.compareAndSet(known, Others.Descriptor(descriptor, known))) return true
        }
    }

    /**
     * Closes what was [taken over][takeOver], once the file's own descriptor is closed. Takes no memory, so a lock is
     * let go on a full heap too; the next to enter any lock file drops this one.
     */
    fun leave(calls: PosixCalls) {
        while (true) {
            val known = others.load()
            if (known !is Others.Descriptor) {
                if (others.compareAndSet(known, Others.Left)) return
            } else if (others.compareAndSet(known, known.next)) {
                calls.close(known.number)
            }
        }
    }

    private sealed interface Others {
        data object None : Others

        data object Left : Others

        class Descriptor(
            val number: Int,
            val next: Others,
        ) : Others
    }
}
