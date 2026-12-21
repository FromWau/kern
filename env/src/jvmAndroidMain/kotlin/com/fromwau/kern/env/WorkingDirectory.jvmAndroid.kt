package com.fromwau.kern.env

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Paths

// Linux names a deleted working directory by its old path with this suffix.
private const val DELETED_SUFFIX = " (deleted)"

internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> {
    // The JDK's own working directory is decoded from `user.dir` and loses every byte its charset cannot spell.
    val folder = systemWorkingDirectoryOrNull() ?: return workingDirectoryWithoutProc()
    val deleted = folder.toString().endsWith(DELETED_SUFFIX) && !Files.exists(folder, LinkOption.NOFOLLOW_LINKS)
    return if (deleted) Err(WorkingDirectoryError.Deleted) else Ok(folder.toKernPath())
}

// Absent where there is no /proc, as on macOS.
private fun systemWorkingDirectoryOrNull(): java.nio.file.Path? = try {
    Files.readSymbolicLink(Paths.get("/proc/self/cwd"))
} catch (_: IOException) {
    null
} catch (_: UnsupportedOperationException) {
    null
}

// A relative path reaches the system as written, so `.` is the real working directory, whatever `user.dir` says.
internal fun workingDirectoryWithoutProc(): Result<Path, WorkingDirectoryError> =
    if (linkCountOfWorkingDirectoryOrNull() == 0) {
        Err(WorkingDirectoryError.Deleted)
    } else {
        Ok(Paths.get("").toAbsolutePath().toKernPath())
    }

// Absent where the file system has no unix view, as on Windows.
private fun linkCountOfWorkingDirectoryOrNull(): Int? = try {
    Files.getAttribute(Paths.get("."), "unix:nlink") as Int
} catch (_: IOException) {
    null
} catch (_: UnsupportedOperationException) {
    null
} catch (_: IllegalArgumentException) {
    null
}
