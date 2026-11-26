package com.fromwau.kern.env

import com.fromwau.kern.text.decodeUtf8
import com.fromwau.kern.text.wellFormed

/**
 * Adds the `NAME=value` [entry], split at its first `=`, unless its name is empty or already here: for a name set
 * twice the first counts, as `getenv` reads it. Windows' hidden per-drive entries, named like `=C:`, have an empty
 * name by this rule.
 */
internal fun MutableMap<String, String>.putEntry(entry: String) {
    val separator = entry.indexOf('=')
    if (separator <= 0) return
    val name = entry.substring(0, separator)
    if (name !in this) this[name] = entry.substring(separator + 1)
}

/**
 * [putEntry] for an entry as bytes, the value decoded as UTF-8 with U+FFFD for what is not. An entry whose name is not
 * UTF-8 is skipped: no `String` could name it to `getenv`, so `get` could never read it.
 */
internal fun MutableMap<String, String>.putEntry(entry: ByteArray) {
    val separator = entry.indexOf('='.code.toByte())
    if (separator <= 0) return
    val nameBytes = entry.copyOfRange(0, separator)
    val name = nameBytes.decodeUtf8()
    if (!name.encodeToByteArray().contentEquals(nameBytes)) return
    if (name !in this) this[name] = entry.decodeUtf8(separator + 1, entry.size)
}

/**
 * Whether [name] can name a variable: not empty, holding neither `=`, which ends a name, nor NUL, and with no unpaired
 * surrogate, which UTF-8 would turn into U+FFFD and so into another name.
 */
internal fun isVariableName(name: String): Boolean =
    name.isNotEmpty() && '=' !in name && '\u0000' !in name && name.wellFormed() == name

/** These variables without the names [isVariableName] refuses, such as Windows' hidden `=C:`, never set by `get`. */
internal fun Map<String, String>.named(): Map<String, String> = filterKeys(::isVariableName)
