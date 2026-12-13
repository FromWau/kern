package com.fromwau.kern.fs

import com.fromwau.kern.env.SystemVariables
import kotlinx.io.files.Path

internal actual fun Path.symlinkHolding(target: String): Path = also { symlinkAt(it, target) }

internal actual val wasiRuntime: WasiRuntime? = WasiRuntime.named(SystemVariables["KERN_WASI_RUNTIME"])
