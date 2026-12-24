package com.fromwau.kern.fs

import com.fromwau.kern.text.encodeUtf8
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.STDERR_FILENO
import platform.posix.write

/** Goes around C's `stderr`, whose lock the end of the program waits for while a full pipe holds the write. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun printToStandardError(text: String) {
    val bytes = "$text\n".encodeUtf8()
    var written = 0
    while (written < bytes.size) {
        val count = bytes.usePinned { write(STDERR_FILENO, it.addressOf(written), (bytes.size - written).convert()) }
        if (count <= 0) return
        written += count
    }
}
