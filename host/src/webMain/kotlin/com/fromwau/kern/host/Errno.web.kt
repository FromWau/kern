@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// Node numbers them as the C library of the host it runs on does; a browser has no error numbers.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = nodeErrnos[this]

private val nodeErrnos: Map<Errno, Int> by lazy {
    val os = nodeModuleOrNull("os") ?: return@lazy emptyMap()
    Errno.entries.mapNotNull { errno -> nodeErrno(os, errno.name)?.let { errno to it } }.toMap()
}

private fun nodeErrno(
    os: JsAny,
    name: String,
): Int? = js("os.constants.errno[name] === undefined ? null : os.constants.errno[name]")
