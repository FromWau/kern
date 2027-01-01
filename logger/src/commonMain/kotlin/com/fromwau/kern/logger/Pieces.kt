package com.fromwau.kern.logger

private const val MAX_BYTES_PER_CHAR = 3

/**
 * Hands [write] the [text] in pieces of at most [maxBytes], for a system log that cuts off what is longer: each ends at
 * the last line break that fits, which the cut replaces, or else between two characters.
 */
internal inline fun writeInPieces(text: String, maxBytes: Int, write: (String) -> Unit) {
    // Most entries fit whatever they hold, which their length alone tells.
    if (text.length <= maxBytes / MAX_BYTES_PER_CHAR) {
        write(text)
        return
    }
    var start = 0
    while (start < text.length) {
        val end = text.pieceEnd(start, maxBytes)
        write(text.substring(start, end))
        start = if (end < text.length && text[end] == '\n') end + 1 else end
    }
}

private fun String.pieceEnd(start: Int, maxBytes: Int): Int {
    var bytes = 0
    var lineBreak = start
    var end = start
    while (end < length) {
        // Before the size: a piece may end at a line break it has no room for.
        if (this[end] == '\n') lineBreak = end
        bytes += this[end].byteCount()
        if (bytes > maxBytes) break
        end++
    }
    return when {
        end == length -> end
        lineBreak > start -> lineBreak
        this[end - 1].isHighSurrogate() && this[end].isLowSurrogate() -> end - 1
        else -> end
    }
}

/** How many bytes of a system log this takes at most. */
internal fun String.byteCount(): Int = sumOf { it.byteCount() }

// As JNI hands text to logcat, which no system log needs more for: two bytes for NUL, three for half a surrogate pair.
private fun Char.byteCount(): Int = when (code) {
    in 0x01..0x7F -> 1
    in 0x00..0x7FF -> 2
    else -> MAX_BYTES_PER_CHAR
}
