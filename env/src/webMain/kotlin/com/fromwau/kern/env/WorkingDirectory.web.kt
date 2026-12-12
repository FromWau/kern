package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> {
    if (!isNode()) return Err(WorkingDirectoryError.Unsupported)
    val answer = nodeWorkingDirectory()
    if (!answer.startsWith(REFUSED)) return Ok(Path(answer))
    val (code, errno) = answer.removePrefix(REFUSED).split(REFUSED)
    return when (code) {
        "ENOENT" -> Err(WorkingDirectoryError.Deleted)
        else -> Err(WorkingDirectoryError.Refused(SystemCause.ofErrnoName(code), errno.toInt()))
    }
}

/** Marks a refusal in [nodeWorkingDirectory]'s answer: no path holds a NUL. */
private const val REFUSED = "\u0000"

// The folder, or NUL, the error's code, NUL and its errno, which Node negates. Node keeps the name it last read and
// reads again after process.chdir.
private fun nodeWorkingDirectory(): String = js(
    "(() => { try { return process.cwd() } catch (e) { return '\\0' + e.code + '\\0' + (-e.errno) } })()",
)
