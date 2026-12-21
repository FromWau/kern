@file:OptIn(ExperimentalWasmJsInterop::class, InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.NameProblem
import com.fromwau.kern.fs.alreadyExists
import com.fromwau.kern.fs.isSymlink
import com.fromwau.kern.fs.pathError
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.IOException

public actual fun Path.mkfifo(): EmptyResult<FileError> = mkfifoOn(hostOs)

/** [mkfifo] on a [host] of that OS. */
internal fun Path.mkfifoOn(host: HostOs): EmptyResult<FileError> {
    pathError()?.let { return Err(it) }
    if (host == HostOs.Windows) return noFifosOnWindows()
    // The command says why it failed only in words, so what is already there is asked of kern:fs first.
    if (isSymlink() is Result.Success) return Err(alreadyExists())
    // spawnSync passes its arguments as strings, so a path that is no exact text cannot reach mkfifo.
    val text = toStringOrNull() ?: return Err(FileError.InvalidName(this, NameProblem.NotUtf8))
    parentsMade()?.let { return Err(it) }
    return made(this, runMkfifo(text, NO_MKFIFO))
}

// As Windows native answers: a mkfifo command on the PATH there, as Git's, would make no FIFO.
private fun Path.noFifosOnWindows(): EmptyResult<FileError> {
    parentsMade()?.let { return Err(it) }
    return Err(FileError.WriteFailed(this, SystemCause.Unsupported, IOException("$this: Windows has no FIFOs")))
}

/** What [runMkfifo] answers where there is no `mkfifo` command to run. */
private const val NO_MKFIFO = "kern:no-mkfifo"

/** What a call that made [path] came to: [failure] is the error code Node threw, or null when it passed. */
private fun made(
    path: Path,
    failure: String?,
): EmptyResult<FileError> = when (failure) {
    null -> Ok(Unit)
    "EEXIST" -> Err(path.alreadyExists())
    NO_MKFIFO -> Err(FileError.WriteFailed(path, SystemCause.Unsupported, IOException("$path: no mkfifo command")))
    else -> Err(FileError.WriteFailed(path, SystemCause.ofErrnoName(failure), IOException("$path: $failure")))
}

// The mkfifo command, as the JVM runs it: null when it passed, [missing] when there is no such command, else the code
// of its spawn error, or EIO.
private fun runMkfifo(
    path: String,
    missing: String,
): String? = js(
    """(() => {
        const childProcess = typeof process.getBuiltinModule === 'function'
            ? process.getBuiltinModule('child_process')
            : require('child_process');
        const run = childProcess.spawnSync('mkfifo', [path], { timeout: 30000 });
        if (run.error && run.error.code === 'ENOENT') return missing;
        if (run.error) return typeof run.error.code === 'string' ? run.error.code : 'EIO';
        return run.status === 0 ? null : 'EIO';
    })()""",
)
