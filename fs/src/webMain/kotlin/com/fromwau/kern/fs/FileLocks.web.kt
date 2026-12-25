@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi

/**
 * An OS lock through `node:ffi` that a JVM holder, a native one and another Node process all contend with, and that
 * the OS frees when its holder dies. On Linux and macOS it is the fcntl lock [LockCalls.tryLock] takes; on Windows the
 * byte range lock [WindowsCalls.tryLock] takes on the whole file, as kern's mingw build takes it with `LockFileEx`.
 * Node's `fs` has no lock call, and `flock` would not exclude the others.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): OsLock {
    lockUnsupportedHere(lockFile)?.let { return OsLock.Failed(NativeUnavailableFailure(it.why)) }
    val locker = try {
        if (hostOs == HostOs.Windows) WindowsLocker(nodeWindows) else libcLocker()
    } catch (e: Exception) {
        return OsLock.Failed(e)
    }
    val fd = try {
        openLockFile(lockFile, target, permissions, newMode)
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }
    val outcome = locker.take(fd, lockFile)
    if (outcome != null) {
        closeQuietly(fd)
        return outcome
    }
    val key = try {
        nodeCall(lockFile) { nodeFs.fstatSync(fd, bigintStats) }.fileKey()
    } catch (_: OsCallFailure) {
        null
    }
    return OsLock.Held(key) { locker.release(fd, lockFile) }
}

/** How this host takes and lets go of the lock on a descriptor. */
private interface NodeLocker {
    /** Null once the lock on [fd] is taken; else what it came to. */
    fun take(
        fd: Int,
        lockFile: Path,
    ): OsLock?

    /** Lets go of the lock on [fd] and closes it. */
    fun release(
        fd: Int,
        lockFile: Path,
    )
}

private fun libcLocker(): NodeLocker {
    val lock = nodeLibc.lock ?: throw NativeUnavailableFailure(NativeUnavailable.UnsupportedCpu)
    return object : NodeLocker {
        override fun take(
            fd: Int,
            lockFile: Path,
        ): OsLock? = tryLock(lock, fd, lockFile)

        // Closing the descriptor is what lets an fcntl lock go.
        override fun release(
            fd: Int,
            lockFile: Path,
        ) = closeNodeFile(fd, lockFile)
    }
}

private class WindowsLocker(
    private val calls: WindowsCalls,
) : NodeLocker {
    override fun take(
        fd: Int,
        lockFile: Path,
    ): OsLock? = windowsLockOutcome(calls.tryLock(fd), lockFile)

    // Windows lets go of a lock left at close only when it gets to it, so a next holder could still be refused.
    override fun release(
        fd: Int,
        lockFile: Path,
    ) {
        val unlocked = calls.unlock(fd)
        closeNodeFile(fd, lockFile)
        if (unlocked != 0) throw windowsFailure(unlocked, lockFile)
    }
}

/** What the Win32 error [code] a Windows lock answered comes to, as on mingw; null for 0, once it is taken. */
internal fun windowsLockOutcome(
    code: Int,
    lockFile: Path,
): OsLock? = when (code) {
    0 -> null
    ERROR_LOCK_VIOLATION -> OsLock.Busy(holderPid = null)
    else -> OsLock.Failed(windowsFailure(code, lockFile))
}

internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? =
    (unsupportedHere(path)?.why ?: nodeLockUnavailable())?.let { FileError.Unsupported(path, it) }

/** Why this Node takes no lock, or null where it does, or where the system libraries would not load. */
internal fun nodeLockUnavailable(
    os: HostOs = hostOs,
    ffiAnswer: () -> NativeUnavailable? = { ffiLockUnavailable },
): NativeUnavailable? =
    when (os) {
        HostOs.Linux, HostOs.Apple.MacOs, HostOs.Windows -> ffiAnswer()
        // kern knows the system libraries and their calls only of Linux, macOS and Windows.
        else -> NativeUnavailable.NodeOnOtherSystem
    }

// O_NONBLOCK: opening a FIFO put at the path waits for no other end; a regular file ignores it.
private fun openLockFile(
    lockFile: Path,
    target: WriteTarget,
    permissions: Int?,
    newMode: Int,
): Int {
    val constants = nodeFs.constants
    val flags = constants.O_RDWR or constants.O_CREAT or (constants.O_NONBLOCK ?: 0) or
        nodeNoFollow(target.followLinks)
    return nodeCall(lockFile) { nodeFs.openSync(target.path.toNodeBuffer(), flags, permissions ?: newMode) }
        .withNodePermissions(lockFile, permissions)
}

/** Null once the lock on [fd] is taken; else what it came to. EACCES and EAGAIN mean another holder has it. */
private fun tryLock(
    lock: LockCalls,
    fd: Int,
    lockFile: Path,
): OsLock? {
    while (true) {
        val errno = lock.tryLock(fd)
        if (errno == 0) return null
        return when (Errno.hereOrNull(errno)) {
            Errno.EINTR -> continue
            Errno.EACCES, Errno.EAGAIN -> OsLock.Busy(lockHolderOrNull(lock.holder(fd)))
            else -> OsLock.Failed(errnoFailure(lockFile, errno))
        }
    }
}

internal actual fun fileKeyAt(path: Path): FileKey? =
    nodeCall(path) { nodeFs.statSync(path.toNodeBuffer(), bigintStats).fileKey() }

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? =
    if (unsupportedHere(path) != null) {
        null
    } else {
        try {
            nodeFs.statSync(path.toNodeBuffer(), bigintStats).fileKey()
        } catch (_: JsException) {
            null
        }
    }

internal actual fun sleepMillis(millis: Long): Boolean {
    waitOnAtomics(millis.toDouble())
    return true
}

private fun waitOnAtomics(millis: Double): Unit =
    js("Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, millis)")

internal actual fun printToStandardError(text: String) = writeToStandardError(nodeFs, text)

// A pipe that is full answers EAGAIN to fs.writeSync, so the console takes the line instead.
private fun writeToStandardError(
    fs: NodeFs,
    text: String,
): Unit = js("(() => { try { fs.writeSync(2, text + '\\n') } catch (e) { console.error(text) } })()")
