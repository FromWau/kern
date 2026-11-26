package com.fromwau.kern.process

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

// ART blocks SIGPIPE on every thread, so a write to a closed pipe is an IOException (EPIPE), seen on an API 36
// emulator. SIGXFSZ stays at its default, but an app runs with no file size limit unless native code sets one.
internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> = Ok(Unit)

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> = Err(WriteSignalError.Unsupported)
