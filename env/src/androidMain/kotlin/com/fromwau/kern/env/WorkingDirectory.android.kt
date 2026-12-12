package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

// The folder the VM started in, which it read once then: changing it later is not possible from Java.
internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> =
    Ok(Path(System.getProperty("user.dir")))
