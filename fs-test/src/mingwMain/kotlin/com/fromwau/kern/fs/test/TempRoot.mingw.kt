package com.fromwau.kern.fs.test

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.GetLastError
import platform.windows.GetTempPathW
import platform.windows.WCHARVar

/** The temp folder GetTempPathW names; throws [IllegalStateException] when it names none, as a test cannot go on. */
@OptIn(ExperimentalForeignApi::class)
internal actual fun systemTempRoot(): Path = memScoped {
    // Asked with no room, it answers the room the path takes, its NUL included.
    val size = GetTempPathW(0u, null)
    val buffer = allocArray<WCHARVar>(size.toInt())
    val length = GetTempPathW(size, buffer)
    check(length in 1u..<size) { "GetTempPathW named no temp folder: error ${GetLastError()}" }
    Path(buffer.toKStringFromUtf16())
}
