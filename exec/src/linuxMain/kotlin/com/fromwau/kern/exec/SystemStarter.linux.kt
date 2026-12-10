@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.kern_exec_environment
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import platform.posix.strlen

internal actual fun unsupportedHere(): ExecError.Unsupported? = null

internal actual fun systemChildStarter(): ChildStarter = LinuxStarter

internal actual fun inheritedEnvironment(): List<ByteArray> {
    val entries = kern_exec_environment() ?: return emptyList()
    val found = mutableListOf<ByteArray>()
    var index = 0
    while (true) {
        val entry = entries[index++] ?: return found
        found += entry.readBytes(strlen(entry).toInt())
    }
}
