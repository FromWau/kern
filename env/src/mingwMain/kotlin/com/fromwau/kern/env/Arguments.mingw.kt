@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.value
import platform.windows.CommandLineToArgvW
import platform.windows.GetCommandLineW
import platform.windows.GetLastError
import platform.windows.LocalFree

internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> = memScoped {
    val count = alloc<IntVar>()
    val words = CommandLineToArgvW(GetCommandLineW(), count.ptr) ?: return@memScoped Err(refusal())
    try {
        // Each word's UTF-16 units as they are, a lone surrogate kept.
        Ok((1 until count.value).map { index -> OsString(words[index]?.toKStringFromUtf16().orEmpty()) })
    } finally {
        LocalFree(words)
    }
}

private fun refusal(): ArgumentsError {
    val code = GetLastError()
    return ArgumentsError.Refused(SystemCause.ofWindowsError(code), code.toInt())
}
