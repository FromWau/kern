@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.process

import com.fromwau.kern.process.signals.kern_process_handle_write_signals
import com.fromwau.kern.process.signals.kern_process_raise_broken_pipe
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import kotlinx.cinterop.ExperimentalForeignApi

internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> =
    when (val failure = kern_process_handle_write_signals()) {
        0 -> Ok(Unit)
        else -> Err(WriteSignalError.System(failure))
    }

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> =
    Err(WriteSignalError.System(kern_process_raise_broken_pipe()))
