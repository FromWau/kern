@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.FreeEnvironmentStringsW
import platform.windows.GetEnvironmentStringsW

// Never asked: on Windows common code finds a name among variablesHere() in any case.
internal actual fun variableHere(name: String): OsString? = variablesHere()[OsString(name)]

// Win32's wide block, its UTF-16 units kept as they are: the C runtime's getenv and _wgetenv read its own copies, made
// from the ANSI environment at startup, which lose what the code page cannot hold and miss later changes.
internal actual fun variablesHere(): Map<OsString, OsString> {
    val variables = LinkedHashMap<OsString, OsString>()
    forEachEntry(variables::putEntry)
    return variables
}

/** Hands [action] each `NAME=value` entry of Win32's wide block in order. */
private fun forEachEntry(action: (String) -> Unit) {
    val block = GetEnvironmentStringsW() ?: return
    try {
        var offset = 0L
        while (block[offset].toInt() != 0) {
            val text = (block + offset)?.toKStringFromUtf16() ?: break
            action(text)
            offset += text.length + 1
        }
    } finally {
        FreeEnvironmentStringsW(block)
    }
}
