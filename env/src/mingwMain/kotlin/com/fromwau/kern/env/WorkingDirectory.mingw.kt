@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.wellFormed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.io.files.Path
import platform.windows.GetCurrentDirectoryW
import platform.windows.GetLastError

internal actual fun workingDirectoryHere(): Result<Path, WorkingDirectoryError> {
    // Asked for its size first, then read; another thread may move the process in between, so the read is retried
    // until the name fits.
    var size = GetCurrentDirectoryW(0u, null)
    while (size != 0u) {
        memScoped {
            val buffer = allocArray<UShortVar>(size.toInt())
            val written = GetCurrentDirectoryW(size, buffer)
            when {
                written == 0u -> return Err(refusal())
                // Written leaves out the closing NUL, so a name that fits is shorter than the buffer.
                written < size -> return Ok(Path(buffer.toKStringFromUtf16().wellFormed()))
                // A longer name than the buffer holds comes back as the size it needs.
                else -> size = written
            }
        }
    }
    return Err(refusal())
}

private fun refusal(): WorkingDirectoryError {
    val code = GetLastError()
    return WorkingDirectoryError.Refused(SystemCause.ofWindowsError(code), code.toInt())
}
