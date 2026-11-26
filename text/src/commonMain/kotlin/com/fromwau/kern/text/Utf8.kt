package com.fromwau.kern.text

/**
 * The bytes from [startIndex] to [endIndex] decoded as UTF-8 by [Utf8Stream]'s rule, one U+FFFD per maximal subpart
 * of an ill-formed sequence, which `decodeToString` does not follow on the JVM.
 */
@InternalKernApi
public fun ByteArray.decodeUtf8(
    startIndex: Int = 0,
    endIndex: Int = size,
): String {
    val bytes = if (startIndex == 0 && endIndex == size) this else copyOfRange(startIndex, endIndex)
    val stream = Utf8Stream()
    return stream.feed(bytes, bytes.size) + stream.end()
}

/**
 * This text with each unpaired surrogate replaced by U+FFFD, as its UTF-8 would decode on every platform. A UTF-8
 * round trip does not do it on the JVM, which encodes an unpaired surrogate as `?`.
 */
@InternalKernApi
public fun String.wellFormed(): String {
    if (none { it.isSurrogate() }) return this
    val text = StringBuilder(length)
    var index = 0
    while (index < length) {
        val char = this[index]
        if (char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
            text.append(char).append(this[index + 1])
            index += 2
        } else {
            text.append(if (char.isSurrogate()) REPLACEMENT else char)
            index++
        }
    }
    return text.toString()
}
