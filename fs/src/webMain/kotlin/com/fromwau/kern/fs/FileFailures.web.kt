@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause

// On JS every throwable is a JsException, so the cast only narrows on Wasm.
@Suppress("USELESS_CAST")
internal actual fun Throwable.platformCause(): SystemCause =
    (this as? JsException)?.nodeErrorOrNull()?.systemCause() ?: SystemCause.Other
