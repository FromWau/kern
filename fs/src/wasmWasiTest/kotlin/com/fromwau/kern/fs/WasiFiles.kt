package com.fromwau.kern.fs

import kotlinx.io.files.Path

internal actual fun Path.symlinkHolding(target: String): Path = error("WASI makes no symlink $this to $target")
