package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.takeWhole

/**
 * A value as a data class prints it, [Path]s and [OsString]s escaped one to one, also in a list, as Rust's `Debug`
 * escapes a backslash and what is not text, so two that differ always print apart. One that is text prints as it is
 * but for a backslash, which prints doubled, so a Windows path shows `C:\\a`; any other value prints as its
 * `toString()`. A [Path] and an [OsString] print whole, never cut: a file or folder name is cut only where the caller
 * hands over [cutToPrint]'s text for it. Shared by kern's modules, so a [Path] in any of their errors and records
 * prints alike.
 */
@InternalKernApi
public fun printed(
    case: String,
    vararg fields: Pair<String, Any?>,
): String = fields.joinToString(prefix = "$case(", postfix = ")") { (field, value) -> "$field=${shown(value)}" }

private fun shown(value: Any?): String = when (value) {
    is Path -> value.toEscapedString()
    is OsString -> value.toEscapedString()
    is List<*> -> value.joinToString(prefix = "[", postfix = "]") { shown(it) }
    else -> value.toString()
}

/**
 * This file or folder name as an error prints it, what is not text escaped and a backslash doubled: past
 * [PRINTED_CHARS] characters, cut there and followed by `... (N bytes)`, N its length in bytes (WTF-8 on Windows). Only
 * a name is cut; a value such as an argv word or a variable's value prints whole, as [printed] shows it.
 */
@InternalKernApi
public fun OsString.cutToPrint(): String {
    val text = toEscapedString()
    if (text.length <= PRINTED_CHARS) return text
    return "${text.takeWhole(PRINTED_CHARS)}... (${encodedBytes().size} bytes)"
}

private const val PRINTED_CHARS = 64
