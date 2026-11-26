package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

// The JVM catches SIGPIPE and SIGXFSZ with its own handler: a failed write is already an IOException, and the process
// cannot die by the signal.
internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> = Ok(Unit)

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> = Err(WriteSignalError.Unsupported)
