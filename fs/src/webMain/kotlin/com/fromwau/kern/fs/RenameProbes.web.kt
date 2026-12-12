package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import kotlinx.io.files.Path

// Node reaches no extended attribute or ACL, so it neither copies them nor sees any, as on Windows native.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path)

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}

internal actual fun syncDirectory(directory: Path): Exception? {
    // Windows opens no folder to sync, and has no folder sync to offer.
    if (hostOs == HostOs.Windows) return null
    val fd = try {
        nodeCall(directory) { nodeFs.openSync(directory.toString(), nodeFs.constants.O_RDONLY, 0) }
    } catch (e: Exception) {
        return e
    }
    val failure = failureOrNull { nodeCall(directory) { nodeFs.fsyncSync(fd) } }
    closeQuietly(fd)
    return failure
}

internal actual val renameReplacesAtomically: Boolean = true
