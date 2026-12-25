package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path, ::carriesAttributes)

/** Whether [path] has an ACL or extended attributes, following symlinks. */
internal expect fun carriesAttributes(path: Path): Boolean

internal actual fun syncDirectory(directory: Path): Exception? {
    val folder = NativeCalls.openAt(WORKING_DIRECTORY, directory.toOsString(), NativeCalls.openFlags.closeOnExec)
    if (folder < 0) return NativeCalls.failure(-folder, about = directory)
    val synced = NativeCalls.sync(folder)
    NativeCalls.close(folder)
    return NativeCalls.failureOrNull(synced, about = directory)
}

internal actual val renameReplacesAtomically: Boolean = true
