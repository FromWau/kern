package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

internal actual fun Path.symlinkHolding(target: String): Path = also { symlinkAt(it, OsString(target)) }

internal actual val onWasi: Boolean = true
