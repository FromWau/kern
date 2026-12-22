package com.fromwau.kern.fs

import android.system.Os
import com.fromwau.kern.path.Path

@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also { Os.symlink(target, toString()) }

internal actual val underWasi: Boolean = false

internal actual val deletesFileNamedAsFolder: Boolean = true
