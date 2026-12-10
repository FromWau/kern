@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.text.wellFormed
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.FreeEnvironmentStringsW
import platform.windows.GetEnvironmentStringsW

// Win32's wide block: the C runtime's getenv and _wgetenv read its own copies, made from the ANSI environment at
// startup, which lose what the code page cannot hold and miss later changes. A name is looked up in the block by its
// exact spelling: GetEnvironmentVariableW would match it in any case.
internal actual fun variableHere(name: String): String? {
    val prefix = "$name="
    var value: String? = null
    forEachEntry { entry ->
        if (entry.startsWith(prefix)) value = entry.substring(prefix.length).wellFormed()
        value == null
    }
    return value
}

internal actual fun variablesHere(): Map<String, String> {
    val variables = LinkedHashMap<String, String>()
    forEachEntry { entry ->
        variables.putEntry(entry)
        true
    }
    return variables.mapValues { it.value.wellFormed() }
}

/** Hands [action] each `NAME=value` entry of Win32's wide block in order, while it answers true. */
private fun forEachEntry(action: (String) -> Boolean) {
    val block = GetEnvironmentStringsW() ?: return
    try {
        var offset = 0L
        while (block[offset].toInt() != 0) {
            val text = (block + offset)?.toKStringFromUtf16() ?: break
            if (!action(text)) break
            offset += text.length + 1
        }
    } finally {
        FreeEnvironmentStringsW(block)
    }
}
