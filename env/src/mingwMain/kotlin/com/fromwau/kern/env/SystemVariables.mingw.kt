@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.env

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.toKStringFromUtf16
import platform.windows.FreeEnvironmentStringsW
import platform.windows.GetEnvironmentStringsW

// Win32's wide block: the C runtime's getenv and _wgetenv read its own copies, made from the ANSI environment at
// startup, which lose what the code page cannot hold and miss later changes.
public actual object SystemVariables : Variables {
    // From the block, by the exact name: GetEnvironmentVariableW would match a name in any case.
    actual override fun get(name: String): String? {
        if (!isVariableName(name)) return null
        val prefix = "$name="
        var value: String? = null
        forEachEntry { entry ->
            if (entry.startsWith(prefix)) value = entry.substring(prefix.length).wellFormed()
            value == null
        }
        return value
    }

    actual override fun all(): Map<String, String> {
        val variables = LinkedHashMap<String, String>()
        forEachEntry { entry ->
            variables.putEntry(entry)
            true
        }
        return variables.named().mapValues { it.value.wellFormed() }
    }
}

// Windows keeps whatever UTF-16 units it was given; UTF-8 round-tripping puts U+FFFD for an unpaired surrogate, as
// every other target reads a bad sequence.
private fun String.wellFormed(): String = encodeToByteArray().decodeToString()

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
