package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause

internal actual fun Throwable.platformCause(): SystemCause =
    (this as? JsException)?.nodeErrorOrNull()?.let { SystemCause.ofErrnoName(it.code) } ?: SystemCause.Other
