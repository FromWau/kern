@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path

/**
 * The [OsCallFailure] for the C library's [errno], which a call made through `node:ffi` left, typed as [nodeCall] types
 * a Node error: by the error's name, which Node's own table gives for this host's numbering.
 */
internal fun errnoFailure(
    path: Path,
    errno: Int,
): OsCallFailure {
    val name = errnoName(errno)
    return OsCallFailure(name?.let(SystemCause::ofErrnoName) ?: SystemCause.Other, path, name ?: "errno $errno", errno)
}

/** The name Node's `os.constants.errno` gives the C library's [errno] on this host, such as `EAGAIN`, or null. */
internal fun errnoName(errno: Int): String? = js(
    """(() => {
        const names = (typeof process.getBuiltinModule === 'function' ? process.getBuiltinModule('os') : require('os'))
            .constants.errno;
        return Object.keys(names).find(name => names[name] === errno) || null;
    })()""",
)
