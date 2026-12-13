package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.ResultError
import kotlinx.io.files.Path

/**
 * This process's working directory: the folder a relative path is read from, as Rust's `std::env::current_dir`
 * answers it.
 *
 * ```kotlin
 * val folder = workingDirectory().getOrElse { Path(".") }
 * ```
 *
 * Linux, Android native and Apple ask `getcwd` on every call, so a folder deleted since the process moved into it is
 * [WorkingDirectoryError.Deleted]; Windows asks `GetCurrentDirectoryW`, and keeps a process's working directory from
 * being deleted. The JVM and Android answer `user.dir`, set at start. Node keeps the name it last read and reads again
 * after `process.chdir`, so it still names a folder deleted after that read. A name that is not valid UTF-8, or UTF-16
 * on Windows, reads with U+FFFD (`�`) in place of each bad sequence. WASI answers `/`, the folder C and Rust on
 * wasip1 read a relative path from; a browser page has no working directory: [WorkingDirectoryError.Unsupported].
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
     */
    public data class Refused(val cause: SystemCause, val errno: Int) : WorkingDirectoryError
}

internal expect fun workingDirectoryHere(): Result<Path, WorkingDirectoryError>
