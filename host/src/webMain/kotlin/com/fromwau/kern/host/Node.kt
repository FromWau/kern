@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** Whether this JavaScript runs on Node, which has a process, its environment and its standard streams. */
@InternalKernApi
public fun isNode(): Boolean = hasNodeProcess()

// Kotlin/Wasm refuses js(code) in a function carrying an annotation outside kotlin.*, such as @InternalKernApi.
private fun hasNodeProcess(): Boolean =
    js("typeof process !== 'undefined' && process.versions != null && typeof process.versions.node === 'string'")
