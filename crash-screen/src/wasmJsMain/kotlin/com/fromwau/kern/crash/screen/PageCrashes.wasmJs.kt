@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

internal actual fun JsAny.kotlinThrowableOrNull(): Throwable? {
    // A coroutine's promise is rejected with a reference to the exception itself, a JsException included.
    val value: Any = this
    if (value is Throwable) return value
    // Any value that is not Kotlin's comes back wrapped in a JsException.
    return toThrowableOrNull()?.takeIf { it !is JsException }
}
