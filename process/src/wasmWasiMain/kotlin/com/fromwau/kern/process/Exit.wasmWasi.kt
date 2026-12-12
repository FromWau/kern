@file:OptIn(ExperimentalWasmInterop::class)

package com.fromwau.kern.process

import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport

internal actual fun exitHere(code: Int): Nothing {
    procExit(code)
    error("proc_exit returned")
}

@WasmImport("wasi_snapshot_preview1", "proc_exit")
private external fun procExit(code: Int)
