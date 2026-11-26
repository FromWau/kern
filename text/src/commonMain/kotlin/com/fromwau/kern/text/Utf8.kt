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
public fun String.wellFormed(): String = wellFormed { REPLACEMENT.toString() }

/** This text with each unpaired surrogate replaced by what [replacement] gives for it, a pair kept as it is. */
@InternalKernApi
public inline fun String.wellFormed(replacement: (Char) -> String): String {
    if (!hasUnpairedSurrogate()) return this
    val text = StringBuilder(length)
    var index = 0
    while (index < length) {
        val char = this[index]
        if (char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
            text.append(char).append(this[index + 1])
            index += 2
        } else {
            if (char.isSurrogate()) text.append(replacement(char)) else text.append(char)
            index++
        }
    }
    return text.toString()
}

/** Whether this text holds a surrogate that is not half of a pair: an emoji's pair is no reason to copy the text. */
@InternalKernApi
public fun String.hasUnpairedSurrogate(): Boolean {
    var index = 0
    while (index < length) {
        val char = this[index]
        when {
            char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate() -> index += 2
            char.isSurrogate() -> return true
            else -> index++
        }
    }
    return false
}

/**
 * This text as UTF-8, each unpaired surrogate as U+FFFD: the same bytes on every platform, where a bare
 * `encodeToByteArray` writes `?` for one on the JVM.
 */
@InternalKernApi
public fun String.encodeUtf8(): ByteArray = wellFormed().encodeToByteArray()

/** How many bytes [encodeUtf8] gives for this text, counted without encoding it. */
@InternalKernApi
public fun String.utf8Size(): Int {
    var size = 0
    var index = 0
    while (index < length) {
        val char = this[index]
        size += when {
            char.code < 0x80 -> 1
            char.code < 0x800 -> 2
            char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate() -> {
                index++
                4
            }
            // Any other char, an unpaired surrogate included as its U+FFFD, takes three.
            else -> 3
        }
        index++
    }
    return size
}
