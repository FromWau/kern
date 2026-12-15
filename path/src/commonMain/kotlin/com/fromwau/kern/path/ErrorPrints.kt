package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.takeWhole

/**
 * A value as a data class prints it, [Path]s and names escaped one to one, as Rust's `Debug` escapes a backslash and
 * what is not text, so two paths that differ always print apart. A name is cut as [cutToPrint] cuts it, so two long
 * names that differ only past the cut can print alike.
 * Shared by kern's modules, so a [Path] in any of their errors prints alike.
 */
@InternalKernApi
public fun printed(
    case: String,
    vararg fields: Pair<String, Any?>,
): String = fields.joinToString(prefix = "$case(", postfix = ")") { (field, value) ->
    val shown = when (value) {
        is Path -> value.toEscapedString()
        is OsString -> value.cutToPrint()
        else -> value.toString()
    }
    "$field=$shown"
}

/**
 * This name as an error prints it, what is not text escaped: past [PRINTED_CHARS] characters, cut there and followed
 * by `... (N bytes)`, N its length in units.
 */
@InternalKernApi
public fun OsString.cutToPrint(): String {
    val text = toEscapedString()
    if (text.length <= PRINTED_CHARS) return text
    return "${text.takeWhole(PRINTED_CHARS)}... (${encodedBytes().size} bytes)"
}

private const val PRINTED_CHARS = 64
