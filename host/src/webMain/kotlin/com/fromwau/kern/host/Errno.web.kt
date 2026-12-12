@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// Node numbers them as the C library of the host it runs on does; a browser has no error numbers.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = nodeErrnos[this]

private val nodeErrnos: Map<Errno, Int> by lazy {
    if (!isNode()) return@lazy emptyMap()
    Errno.entries.mapNotNull { errno -> nodeErrno(errno.name)?.let { errno to it } }.toMap()
}

private fun nodeErrno(name: String): Int? = js(
    """(() => {
        const errno = (typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('os') : require('os'))
            .constants.errno[name];
        return errno === undefined ? null : errno;
    })()""",
)
