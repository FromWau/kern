package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

// Node ignores SIGPIPE and SIGXFSZ, so a failed write is an error; a browser writes to no pipe.
internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> = Ok(Unit)

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> = Err(WriteSignalError.Unsupported)
