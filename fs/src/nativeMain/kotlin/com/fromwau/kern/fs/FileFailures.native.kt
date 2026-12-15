package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.posix.errno
import platform.posix.strerror

// A native call's failure is an OsCallFailure carrying its own cause; any other exception names none.
internal actual fun Throwable.platformCause(): SystemCause = SystemCause.Other

/**
 * The failure the last system call reported through `errno`, or [code] when given, in the platform's words, led by
 * [about], the file the call was made on. Read it right after the call.
 */
@OptIn(ExperimentalForeignApi::class, InternalKernApi::class)
internal fun errnoFailure(
    about: Path,
    code: Int = errno,
): OsCallFailure = OsCallFailure(SystemCause.ofErrno(code), about, strerror(code)?.toKString() ?: "errno $code", code)
