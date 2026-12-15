@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import platform.posix.ENOENT
import platform.posix.errno
import platform.posix.free
import platform.posix.getcwd
import platform.posix.strlen

internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> {
    // No buffer: the C library allocates one as long as the name, so no name is too long.
    val name = getcwd(null, 0.convert()) ?: return Err(refusalOf(errno))
    return try {
        Ok(Path(OsString.fromSystemBytes(name.readBytes(strlen(name).convert()))))
    } finally {
        free(name)
    }
}

private fun refusalOf(errno: Int): WorkingDirectoryError = when (errno) {
    ENOENT -> WorkingDirectoryError.Deleted
    else -> WorkingDirectoryError.Refused(SystemCause.ofErrno(errno), errno)
}
