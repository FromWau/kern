@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.crash.screen

import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.JsAny
import kotlin.js.js

/**
 * Runs [block] with the page's [storage], `localStorage` or `sessionStorage`, swapped by [swap], which answers what
 * [restoreStorage] puts back.
 */
internal fun withStorage(
    storage: String,
    swap: (String) -> JsAny?,
    block: () -> Unit,
) {
    val before = swap(storage)
    try {
        block()
    } finally {
        restoreStorage(storage, before)
    }
}

internal fun refuseStorage(storage: String): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, storage); " +
        "Object.defineProperty(globalThis, storage, " +
        "{ configurable: true, get: () => { throw new Error('refused') } }); return before || null })()",
)

internal fun hideStorage(storage: String): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, storage); " +
        "Object.defineProperty(globalThis, storage, " +
        "{ configurable: true, get: () => undefined }); return before || null })()",
)

internal fun fillStorage(storage: String): JsAny? = js(
    "(() => { const before = Object.getOwnPropertyDescriptor(globalThis, storage); " +
        "const full = { setItem: () => { throw new Error('full') } }; " +
        "Object.defineProperty(globalThis, storage, " +
        "{ configurable: true, get: () => full }); return before || null })()",
)

private fun restoreStorage(
    storage: String,
    before: JsAny?,
): Unit = js(
    "(() => { if (before) { Object.defineProperty(globalThis, storage, before) } " +
        "else { delete globalThis[storage] } })()",
)
