@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.alreadyExists
import com.fromwau.kern.fs.isSymlink
import com.fromwau.kern.fs.of
import com.fromwau.kern.fs.pathError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Paths

public actual fun Path.hardLinkTo(target: Path): EmptyResult<FileError> {
    (pathError() ?: target.pathError())?.let { return Err(it) }
    parentsMade()?.let { return Err(it) }
    return made(this) { Files.createLink(Paths.get(toString()), Paths.get(target.toString())) }
}

public actual fun Path.mkfifo(): EmptyResult<FileError> {
    pathError()?.let { return Err(it) }
    // The command says why it failed only in words, so what is already there is asked of kern:fs first.
    if (isSymlink() is Result.Success) return Err(alreadyExists())
    parentsMade()?.let { return Err(it) }
    return made(this) {
        val command = ProcessBuilder("mkfifo", toString()).redirectErrorStream(true).start()
        val output = command.inputStream.readBytes().decodeToString()
        val exitCode = command.waitFor()
        if (exitCode != 0) throw IOException("mkfifo exited with $exitCode: $output")
    }
}

/** Runs [make], which creates [path], answering an I/O failure it threw as fs answers a failed creation. */
internal inline fun made(
    path: Path,
    make: () -> Unit,
): EmptyResult<FileError> = try {
    make()
    Ok(Unit)
} catch (_: FileAlreadyExistsException) {
    Err(path.alreadyExists())
} catch (e: IOException) {
    Err(FileError.WriteFailed(path, SystemCause.of(e), e))
} catch (e: InterruptedException) {
    // Process.waitFor clears the interrupt as it throws, so it is set again for whoever asked this thread to stop.
    Thread.currentThread().interrupt()
    throw e
}
