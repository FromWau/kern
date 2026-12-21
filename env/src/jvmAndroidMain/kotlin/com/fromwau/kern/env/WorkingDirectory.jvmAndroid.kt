package com.fromwau.kern.env

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import java.io.IOException
import java.nio.file.AccessDeniedException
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
 * the JVM started in, so a folder no longer there under that name, deleted or moved, is Deleted.
 */
internal fun workingDirectoryWithoutProc(getcwd: Getcwd? = foreignGetcwd): Result<Path, WorkingDirectoryError> {
    when (val answer = getcwd?.callOrNull()) {
        is GetcwdAnswer.Named -> return Ok(answer.path)
        is GetcwdAnswer.Failed -> return Err(getcwdRefusal(answer.errno))
        null -> {}
    }
    val started = Paths.get(System.getProperty("user.dir"))
    // Not by a link count of 0: macOS counts a deleted folder's links as its entries plus two.
    val stillThere = try {
        Files.isSameFile(Paths.get("."), started)
    } catch (_: NoSuchFileException) {
        false
    } catch (_: AccessDeniedException) {
        return Err(WorkingDirectoryError.Refused(SystemCause.Denied, Errno.EACCES.valueHere()!!))
    } catch (_: IOException) {
        return Err(WorkingDirectoryError.Refused(SystemCause.Other, NO_ERRNO))
    }
    return if (stillThere) Ok(started.toAbsolutePath().toKernPath()) else Err(WorkingDirectoryError.Deleted)
}

// The JDK keeps a failed call's errno to itself.
private const val NO_ERRNO = 0

// A foreign call reached by reflection that fails at call time leaves the user.dir answer.
private fun Getcwd.callOrNull(): GetcwdAnswer? = try {
    call()
} catch (_: ReflectiveOperationException) {
    null
}
