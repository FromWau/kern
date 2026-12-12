package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.result.EmptyResult
import kotlinx.io.files.Path

public actual fun Path.hardLinkTo(target: Path): EmptyResult<FileError> = TODO("Node: Task 5")

public actual fun Path.mkfifo(): EmptyResult<FileError> = TODO("Node: Task 5")
