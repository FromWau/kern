package com.fromwau.kern.fs

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.files.Path
import platform.posix.symlink

@OptIn(ExperimentalForeignApi::class)
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also { check(symlink(target, toString()) == 0) }

internal actual val wasiRuntime: WasiRuntime? = null
