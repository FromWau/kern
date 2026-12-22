package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.symlink

@OptIn(ExperimentalForeignApi::class)
@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also { check(symlink(target, toString()) == 0) }

internal actual val underWasi: Boolean = false

internal actual val deletesFileNamedAsFolder: Boolean = false
