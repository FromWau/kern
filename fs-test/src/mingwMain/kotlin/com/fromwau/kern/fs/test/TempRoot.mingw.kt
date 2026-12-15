package com.fromwau.kern.fs.test

import com.fromwau.kern.path.Path
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.GetTempPathW
import platform.windows.WCHARVar

@OptIn(ExperimentalForeignApi::class)
internal actual fun systemTempRoot(): Path = memScoped {
    val buffer = allocArray<WCHARVar>(LONGEST_PATH)
    val length = GetTempPathW(LONGEST_PATH.convert(), buffer)
    if (length == 0u || length >= LONGEST_PATH.convert<UInt>()) Path("") else Path(buffer.toKStringFromUtf16())
}

/** The longest path the wide Windows calls take, in UTF-16 units. */
private const val LONGEST_PATH = 32_768
