@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.text.wellFormed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.FreeEnvironmentStringsW
import platform.windows.GetEnvironmentStringsW

// Never asked: on Windows common code finds a name among variablesHere() in any case.
internal actual fun variableHere(name: String): String? = variablesHere()[name]

// Win32's wide block: the C runtime's getenv and _wgetenv read its own copies, made from the ANSI environment at
// startup, which lose what the code page cannot hold and miss later changes.
internal actual fun variablesHere(): Map<String, String> {
    val variables = LinkedHashMap<String, String>()
    forEachEntry(variables::putEntry)
    return variables.mapValues { it.value.wellFormed() }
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
