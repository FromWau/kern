package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import kotlinx.io.files.Path

// fs makes no file calls on WASI, so neither do its helpers.
public actual fun Path.hardLinkTo(target: Path): EmptyResult<FileError> =
    Err(FileError.Unsupported(this, NativeUnavailable.Wasi))

public actual fun Path.mkfifo(): EmptyResult<FileError> = Err(FileError.Unsupported(this, NativeUnavailable.Wasi))
