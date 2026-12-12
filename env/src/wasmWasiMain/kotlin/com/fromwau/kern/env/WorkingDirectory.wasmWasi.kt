package com.fromwau.kern.env

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

// wasi_snapshot_preview1 has no working directory, only the folders the host pre-opens.
internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> = Err(WorkingDirectoryError.Unsupported)
