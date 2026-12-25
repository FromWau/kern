package com.fromwau.kern.fs

import android.system.Os
import com.fromwau.kern.path.Path
import java.nio.file.FileSystemException

@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also { Os.symlink(target, toString()) }

internal actual val underWasi: Boolean = false

internal actual val readsAccess: Boolean = true

/** What [nioCall] throws for a bare FileSystemException at [path], as java.nio raises for most errnos. */
internal fun bareFailureAt(
    path: Path,
    followLast: Boolean = false,
): Exception = try {
    nioCall(path, followLast) { throw FileSystemException(path.toString()) }
} catch (e: Exception) {
    e
}
