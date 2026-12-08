@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.readlink

/** The path of this test binary, to run it again in a process of its own. */
internal fun thisTestBinary(): String = memScoped {
    val buffer = allocArray<ByteVar>(4096)
    val length = readlink("/proc/self/exe", buffer, 4095u).toInt()
    check(length > 0)
    buffer.readBytes(length).decodeToString()
}

/** This string as one shell word, whatever it holds. */
internal fun String.shellQuoted(): String = "'" + replace("'", "'\\''") + "'"
