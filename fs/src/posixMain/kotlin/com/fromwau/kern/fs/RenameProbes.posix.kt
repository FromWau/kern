package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.fsync
import platform.posix.open

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path, ::carriesAttributes)

/** Whether [path] has an ACL or extended attributes, following symlinks. */
internal expect fun carriesAttributes(path: Path): Boolean

internal actual fun syncDirectory(directory: Path): Exception? = sync(directory)

@OptIn(ExperimentalForeignApi::class)
private fun sync(path: Path): Exception? {
    val descriptor = memScoped { open(cPath(path), O_RDONLY or O_CLOEXEC) }
    if (descriptor < 0) return errnoFailure(about = path)
    val failure = if (retryingInterrupted { fsync(descriptor) } == 0) null else errnoFailure(about = path)
    close(descriptor)
    return failure
}

internal actual val renameReplacesAtomically: Boolean = true
