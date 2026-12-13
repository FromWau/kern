@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.wellFormed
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

internal actual fun argumentsHere(): Result<List<String>, ArgumentsError> = memScoped {
    val count = alloc<IntVar>()
    val words = CommandLineToArgvW(GetCommandLineW(), count.ptr) ?: return@memScoped Err(refusal())
    try {
        Ok((1 until count.value).map { index -> words[index]?.toKStringFromUtf16()?.wellFormed().orEmpty() })
    } finally {
        LocalFree(words)
    }
}

private fun refusal(): ArgumentsError {
    val code = GetLastError()
    return ArgumentsError.Refused(SystemCause.ofWindowsError(code), code.toInt())
}
