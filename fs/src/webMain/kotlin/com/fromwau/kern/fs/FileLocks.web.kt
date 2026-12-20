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
 * An fcntl lock through `node:ffi`, as [LockCalls.tryLock] takes it: a JVM holder, a native one and another Node
 * process all contend with it, and the OS frees it when its holder dies. Node's `fs` has no lock call, and `flock`
 * would not exclude the others.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock {
    lockUnsupportedHere(lockFile)?.let { return OsLock.Failed(NativeUnavailableFailure(it.why)) }
    val lock = try {
        nodeLibc.lock ?: throw NativeUnavailableFailure(NativeUnavailable.UnsupportedCpu)
    } catch (e: Exception) {
        return OsLock.Failed(e)
    }
    val fd = try {
        openLockFile(lockFile, permissions, newMode)
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }
    val outcome = tryLock(lock, fd, lockFile)
    if (outcome != null) {
        closeQuietly(fd)
        return outcome
    }
    val key = try {
        nodeCall(lockFile) { nodeFs.fstatSync(fd, bigintStats) }.fileKey()
    } catch (_: OsCallFailure) {
        null
    }
    return OsLock.Held(key) { closeNodeFile(fd, lockFile) }
}

internal actual fun lockUnsupportedHere(path: Path): FileError.Unsupported? =
    (unsupportedHere(path)?.why ?: nodeLockUnavailable())?.let { FileError.Unsupported(path, it) }

/** Why this Node takes no lock, or null where it does, or where the C library would not load. */
internal fun nodeLockUnavailable(
    os: HostOs = hostOs,
    ffiAnswer: () -> NativeUnavailable? = { ffiLockUnavailable },
): NativeUnavailable? =
    when (os) {
        // LockFileEx takes a HANDLE, which Node's descriptors do not give.
        HostOs.Windows -> NativeUnavailable.NodeOnWindows
        HostOs.Linux, HostOs.Apple.MacOs -> ffiAnswer()
        // kern knows the C library's name and errno call only of Linux and macOS.
        else -> NativeUnavailable.NodeOnOtherSystem
    }

// O_NONBLOCK: opening a FIFO put at the path waits for no other end; a regular file ignores it.
private fun openLockFile(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): Int {
    val constants = nodeFs.constants
    val flags = constants.O_RDWR or constants.O_CREAT or (constants.O_NONBLOCK ?: 0)
    return nodeCall(lockFile) { nodeFs.openSync(lockFile.toNodeBuffer(), flags, permissions ?: newMode) }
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
            Errno.EACCES, Errno.EAGAIN -> OsLock.Busy(holderPid = null)
            else -> OsLock.Failed(errnoFailure(lockFile, errno))
        }
    }
}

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
