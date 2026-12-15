@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path

/** The [OsCallFailure] for the C library's [errno], which a call made through `node:ffi` left. */
internal fun errnoFailure(
    path: Path,
    errno: Int,
): OsCallFailure = OsCallFailure(SystemCause.ofErrno(errno), path, errnoName(nodeOs, errno) ?: "errno $errno", errno)

/** The name Node's `os.constants.errno` gives the C library's [errno] on this host, such as `EAGAIN`, or null. */
private fun errnoName(
    os: NodeOs,
    errno: Int,
): String? = js("Object.keys(os.constants.errno).find(name => os.constants.errno[name] === errno) || null")
