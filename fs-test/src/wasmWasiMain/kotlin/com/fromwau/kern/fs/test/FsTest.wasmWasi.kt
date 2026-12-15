@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.fs.pathError
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.IOException

// Preview1 has no call that makes a FIFO.
public actual fun Path.mkfifo(): EmptyResult<FileError> {
    pathError()?.let { return Err(it) }
    parentsMade()?.let { return Err(it) }
    return Err(FileError.WriteFailed(this, SystemCause.Unsupported, IOException("$this: WASI has no FIFOs")))
}
