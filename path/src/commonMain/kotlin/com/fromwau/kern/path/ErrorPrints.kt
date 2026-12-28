package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

/**
 * A value as a data class prints it, [Path]s and [OsString]s escaped one to one, also in a list, as Rust's `Debug`
 * escapes a backslash, what does not show and what is not text, so two that differ always print apart. One that is text
 * that shows prints as it is but for a backslash, which prints doubled, so a Windows path shows `C:\\a`; any other
 * value prints as its `toString()`. A [Path] and an [OsString] print whole, never cut: a file or folder name is cut
 * only where the caller hands over [cutToPrint]'s text for it. Shared by kern's modules, so a [Path] in any of their
 * errors and records prints alike.
 */
@InternalKernApi
public fun printed(
    case: String,
    vararg fields: Pair<String, Any?>,
): String = fields.joinToString(prefix = "$case(", postfix = ")") { (val field = first, val value = second) ->
    "$field=${shown(value)}"
}

private fun shown(value: Any?): String = when (value) {
    is Path -> value.toEscapedString()
    is OsString -> value.toEscapedString()
    is List<*> -> value.joinToString(prefix = "[", postfix = "]") { shown(it) }
    else -> value.toString()
}

/**
 * This file or folder name as an error prints it, escaped as [toEscapedString] does: past
 * [PRINTED_CHARS] characters, cut before the first escape or character that would pass them and followed by
 * `... (N bytes)`, N its length in bytes (WTF-8 on Windows). Only a name is cut; a value such as an argv word or a
 * variable's value prints whole, as [printed] shows it.
 */
@InternalKernApi
public fun OsString.cutToPrint(): String = cutToPrint(hostFlavour)

internal fun OsString.cutToPrint(flavour: Flavour): String {
    val text = escaped(flavour)
    if (text.length <= PRINTED_CHARS) return text
    return "${text.takeWholeEscapes(PRINTED_CHARS)}... (${encodedBytes().size} bytes)"
}

/** The longest start of this escaped text within [maxChars] characters that cuts no escape and no surrogate pair. */
private fun String.takeWholeEscapes(maxChars: Int): String {
    var end = 0
    while (end < length) {
        val next = end + pieceLengthAt(end)
        if (next > maxChars) break
        end = next
    }
    return substring(0, end)
}

/** How many characters the piece at [index] takes: an escape (`\\`, `\xE9`, `\u{d800}`), a pair, or one character. */
private fun String.pieceLengthAt(index: Int): Int = when {
    this[index] == '\\' && this[index + 1] == 'x' -> BYTE_ESCAPE_CHARS
    this[index] == '\\' && this[index + 1] == 'u' -> indexOf('}', index) + 1 - index
    this[index] == '\\' -> 2
    this[index].isHighSurrogate() && getOrNull(index + 1)?.isLowSurrogate() == true -> 2
    else -> 1
}

private const val BYTE_ESCAPE_CHARS = 4

private const val PRINTED_CHARS = 64
