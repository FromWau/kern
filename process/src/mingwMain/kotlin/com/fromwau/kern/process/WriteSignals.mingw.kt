package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

// Windows has no SIGPIPE or SIGXFSZ: a failed write is always an error.
internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> = Ok(Unit)

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> = Err(WriteSignalError.Unsupported)
