package com.fromwau.kern.env

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError

/**
 * This process's working directory: the folder a relative path is read from, as Rust's `std::env::current_dir`
 * answers it.
 *
 * ```kotlin
 * val folder = workingDirectory().getOrElse { Path(".") }
 * ```
 *
 * The path holds the bytes the system gave, or on Windows its UTF-16 units, so a name that is not valid UTF-8, or
 * UTF-16 on Windows, names the same folder.
 *
 * - Linux and Apple ask `getcwd` on every call, so a folder deleted since the process moved into it is
 *   [WorkingDirectoryError.Deleted]. Windows asks `GetCurrentDirectoryW`, and keeps a process's working directory from
 *   being deleted.
 * - The JVM and Android read `/proc/self/cwd` on every call, so a deleted folder is Deleted there too. Where there is
 *   no `/proc`, as on macOS and the BSDs, a JVM from JDK 22 asks `getcwd` as Apple native does; the JDK prints a
 *   warning on its first use unless the app runs with `--enable-native-access=ALL-UNNAMED`. A JDK before 22, one that
 *   denies native access, and every JVM on Windows answer `user.dir`, set at start and decoded as the JDK decodes it.
 *   Once `.` is no longer that folder, deleted or moved since the start, they answer Deleted. Under a folder that may
 *   not be searched, where `.` cannot be checked, they name the folder they started in, as `getcwd` does.
 * - Node asks `process.cwd()`, which keeps the name it last read and reads again after `process.chdir`, so it still
 *   names a folder deleted after that read. Only a name holding U+FFFD (`�`) is read again as bytes.
 * - WASI answers `/`, the folder C and Rust on wasip1 read a relative path from. A browser page has no working
 *   directory: [WorkingDirectoryError.Unsupported].
 */
public fun workingDirectory(): Result<Path, WorkingDirectoryError> = workingDirectoryHere()

/** Why [workingDirectory] has no folder to name. */
public sealed interface WorkingDirectoryError : ResultError {
    /** The working directory was deleted since the process moved into it (`ENOENT`). */
    public data object Deleted : WorkingDirectoryError

    /** There is none: a browser page has no process. */
    public data object Unsupported : WorkingDirectoryError

    /**
     * The system refused for [cause], read from the error number [errno]: `getcwd`'s errno, or the Win32 error
     * `GetLastError` answers on Windows. [SystemCause.Denied] (`EACCES`) is a folder on the way that may not be read.
     * A JVM that answers `user.dir` is told no number, and gives 0, as does a native image that cannot read it.
     */
    public data class Refused(val cause: SystemCause, val errno: Int) : WorkingDirectoryError
}

internal expect fun workingDirectoryHere(): Result<Path, WorkingDirectoryError>

/** Why `getcwd` failed with [errno], as this platform numbers it. */
internal fun getcwdRefusal(errno: Int): WorkingDirectoryError =
    if (Errno.hereOrNull(errno) == Errno.ENOENT) {
        WorkingDirectoryError.Deleted
    } else {
        WorkingDirectoryError.Refused(SystemCause.ofErrno(errno), errno)
    }
