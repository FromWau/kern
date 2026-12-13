package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.io.files.Path

// wasi-libc's emulated working directory starts at `/`, so C and Rust programs on wasip1 read relative paths from there.
internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> = Ok(Path("/"))
