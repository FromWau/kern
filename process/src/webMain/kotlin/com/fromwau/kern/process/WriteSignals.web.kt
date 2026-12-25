package com.fromwau.kern.process

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.isNode
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok

// Node ignores SIGPIPE and SIGXFSZ, so a failed write is an error; a browser writes to no pipe.
internal actual fun installWriteSignals(): EmptyResult<WriteSignalError> = Ok(Unit)

internal actual fun raiseBrokenPipe(): EmptyResult<WriteSignalError> {
    if (!isNode() || hostOs == HostOs.Windows) return Err(WriteSignalError.Unsupported)
    // Any exit ends the process as the stop decides once a request arrived.
    installedStop?.request?.let { processExit(it.exitCode) }
    endBySignal("SIGPIPE")
    return Err(WriteSignalError.Unsupported)
}
