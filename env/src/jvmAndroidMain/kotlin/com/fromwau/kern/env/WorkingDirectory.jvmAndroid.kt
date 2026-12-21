package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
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

/**
 * Where there is no `/proc`, as on macOS, [getcwd] answers as native kern does. Without it, `user.dir` is the folder
 * the JVM started in, so a folder no longer there under that name, deleted or moved, is Deleted: macOS counts a
 * deleted folder's links as its entries plus two, never 0.
 */
internal fun workingDirectoryWithoutProc(getcwd: Getcwd? = foreignGetcwd): Result<Path, WorkingDirectoryError> {
    if (getcwd != null) {
        return when (val answer = getcwd.call()) {
            is GetcwdAnswer.Named -> Ok(answer.path)
            is GetcwdAnswer.Failed -> Err(refusalOf(answer.errno))
        }
    }
    val started = Paths.get(System.getProperty("user.dir"))
    val stillThere = try {
        Files.isSameFile(Paths.get("."), started)
    } catch (_: NoSuchFileException) {
        false
    }
    return if (stillThere) Ok(started.toAbsolutePath().toKernPath()) else Err(WorkingDirectoryError.Deleted)
}

private fun refusalOf(errno: Int): WorkingDirectoryError = when (errno) {
    ENOENT -> WorkingDirectoryError.Deleted
    else -> WorkingDirectoryError.Refused(SystemCause.ofErrno(errno), errno)
}

private const val ENOENT = 2
