@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/** Whether this JavaScript runs on Node, which has a process, its environment and its standard streams. */
@InternalKernApi
public fun isNode(): Boolean = hasNodeProcess()

// Kotlin/Wasm refuses js(code) in a function carrying an annotation outside kotlin.*, such as @InternalKernApi.
private fun hasNodeProcess(): Boolean =
    js("typeof process !== 'undefined' && process.versions != null && typeof process.versions.node === 'string'")

/**
 * The Node built-in module [name], such as `fs`, or null off Node and where this Node has none by that name.
 *
 * The one place that loads one: a bundler for browsers looks for each module named in the text of a `require`, and
 * ends with an error where a browser has none, so [name] must not stand in it.
 */
@InternalKernApi
public fun nodeModuleOrNull(name: String): JsAny? = if (isNode()) builtinModuleOrNull(name) else null

// A Node before 20.16 has no `getBuiltinModule`; its CommonJS `require` finds the same modules, and throws for a
// missing one.
private fun builtinModuleOrNull(name: String): JsAny? = js(
    "(() => { try { return (typeof process.getBuiltinModule === 'function' ? " +
        "process.getBuiltinModule(name) : require(name)) || null } catch (e) { return null } })()",
)
