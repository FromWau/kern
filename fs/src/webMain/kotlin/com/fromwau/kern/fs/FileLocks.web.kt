@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path

/**
 * `lockf(fd, F_TLOCK, 0)` through `node:ffi`, which is `fcntl`'s lock: a JVM holder, a native one and another Node
 * process all contend with it, and the OS frees it when its holder dies. Node's `fs` has no lock call, and `flock`
 * would not exclude the others.
 */
internal actual fun tryOsLock(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): OsLock {
    unsupportedHere(lockFile)?.let { return OsLock.Failed(NativeUnavailableFailure(it.why)) }
    // LockFileEx takes a HANDLE, which Node's descriptors do not give.
    if (hostOs == HostOs.Windows) return OsLock.Failed(NativeUnavailableFailure(NativeUnavailable.NodeOnWindows))
    val libc = try {
        nodeLibc
    } catch (e: Exception) {
        return OsLock.Failed(e)
    }
    val fd = try {
        openLockFile(lockFile, permissions, newMode)
    } catch (e: OsCallFailure) {
        return OsLock.NotOpened(e)
    }
    val outcome = tryLockf(libc, fd, lockFile)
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

// O_NONBLOCK: opening a FIFO put at the path waits for no other end; a regular file ignores it.
private fun openLockFile(
    lockFile: Path,
    permissions: Int?,
    newMode: Int,
): Int {
    val constants = nodeFs.constants
    val flags = constants.O_RDWR or constants.O_CREAT or (constants.O_NONBLOCK ?: 0)
    return nodeCall(lockFile) { nodeFs.openSync(lockFile.toString(), flags, permissions ?: newMode) }
        .withNodePermissions(lockFile, permissions)
}

/** Null once the lock on [fd] is taken; else what it came to. EACCES and EAGAIN mean another process holds it. */
private fun tryLockf(
    libc: NodeLibc,
    fd: Int,
    lockFile: Path,
): OsLock? {
    while (libc.lockf(fd, Lockf.TestAndLock.command) != 0) {
        val errno = libc.errno()
        when (errnoName(errno)) {
            "EINTR" -> continue
            "EACCES", "EAGAIN" -> return OsLock.Busy(holderPid = null)
            else -> return OsLock.Failed(errnoFailure(lockFile, errno))
        }
    }
    return null
}

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? =
    if (unsupportedHere(path) != null) {
        null
    } else {
        try {
            nodeFs.statSync(path.toString(), bigintStats).fileKey()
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
