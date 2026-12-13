package com.fromwau.kern.fs.test

import com.fromwau.kern.env.SystemVariables

internal actual val wasiRuntime: WasiRuntime? = WasiRuntime.named(SystemVariables["KERN_WASI_RUNTIME"])
