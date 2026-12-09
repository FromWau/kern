@file:OptIn(ExperimentalForeignApi::class, InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.alreadyExists
import com.fromwau.kern.fs.pathError
import com.fromwau.kern.fs.win32.kern_fs_CreateHardLinkW
import com.fromwau.kern.fs.win32.kern_fs_lastError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.convert
import kotlinx.io.IOException
import kotlinx.io.files.Path
import platform.windows.ERROR_ALREADY_EXISTS

public actual fun Path.hardLinkTo(target: Path): EmptyResult<FileError> {
    (pathError() ?: target.pathError())?.let { return Err(it) }
    parentsMade()?.let { return Err(it) }
    if (kern_fs_CreateHardLinkW(toString(), target.toString(), null) != 0) return Ok(Unit)
    val code = kern_fs_lastError()
    if (code == ERROR_ALREADY_EXISTS.convert<UInt>()) return Err(alreadyExists())
    return Err(FileError.WriteFailed(this, SystemCause.ofWindowsError(code), IOException("$this: windows error $code")))
}

public actual fun Path.mkfifo(): EmptyResult<FileError> {
    pathError()?.let { return Err(it) }
    parentsMade()?.let { return Err(it) }
    return Err(FileError.WriteFailed(this, SystemCause.Other, UnsupportedOperationException("Windows has no FIFOs")))
}
