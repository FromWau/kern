package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

@IgnorableReturnValue
internal actual fun Path.symlinkHolding(target: String): Path = also { symlinkAt(it, OsString(target)) }

internal actual val underWasi: Boolean = true

internal actual val deletesFileNamedAsFolder: Boolean = false
