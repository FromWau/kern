package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path, ::carriesAttributes)

/** Whether [path] has an ACL or extended attributes, following symlinks. */
internal expect fun carriesAttributes(path: Path): Boolean

internal actual fun syncDirectory(directory: Path): Exception? = NativeCalls.syncFolder(directory)

internal actual val renameReplacesAtomically: Boolean = true
