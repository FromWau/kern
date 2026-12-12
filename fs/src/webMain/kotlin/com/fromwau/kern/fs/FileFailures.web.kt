package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path

internal actual fun Throwable.platformCause(): SystemCause = TODO("Node: Task 2")
