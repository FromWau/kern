package com.fromwau.kern.text

/**
 * The first [maxChars] UTF-16 units of this text, or all of it when shorter, one fewer when the last would be a high
 * surrogate, so a surrogate pair is never cut in two.
 */
@InternalKernApi
public fun String.takeWhole(maxChars: Int): String {
    val start = take(maxChars)
    return if (start.lastOrNull()?.isHighSurrogate() == true) start.dropLast(1) else start
}

/**
 * The longest start of this text that takes at most [maxBytes] bytes in UTF-8, as [utf8Size] counts them, never
 * cutting a surrogate pair in two.
 */
@InternalKernApi
public fun String.takeUtf8Bytes(maxBytes: Int): String {
    var bytes = 0
    var end = 0
    while (end < length) {
        val char = this[end]
        val step = if (char.isHighSurrogate() && end + 1 < length && this[end + 1].isLowSurrogate()) 2 else 1
        val size = substring(end, end + step).utf8Size()
        if (bytes + size > maxBytes) break
        bytes += size
        end += step
    }
    return substring(0, end)
}
