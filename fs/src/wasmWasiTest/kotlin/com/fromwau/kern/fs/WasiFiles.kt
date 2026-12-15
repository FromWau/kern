package com.fromwau.kern.fs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrNull

internal actual fun Path.symlinkHolding(target: String): Path = also { symlinkAt(it, OsString(target)) }

internal actual val wasiRuntime: WasiRuntime? = WasiRuntime.named(SystemVariables["KERN_WASI_RUNTIME"].getOrNull())
