package com.fromwau.kern.text

private const val SURROGATE_BYTES = 3

/** The bytes from [startIndex] to [endIndex] decoded as UTF-8 by [Utf8Stream]'s rule, the same on every platform. */
@InternalKernApi
public fun ByteArray.decodeUtf8(
    startIndex: Int = 0,
    endIndex: Int = size,
    keepsSurrogates: Boolean = true,
): String {
    val bytes = if (startIndex == 0 && endIndex == size) this else copyOfRange(startIndex, endIndex)
    val stream = Utf8Stream(keepsSurrogates)
    return stream.feed(bytes, bytes.size) + stream.end()
}

/** This text with each unpaired surrogate replaced by U+FFFD, for showing it to people. */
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
 * This text as UTF-8, each unpaired surrogate kept as its own three bytes, as WTF-8 has it, so [decodeUtf8] gives this
 * text back and two different texts never have the same bytes. A bare `encodeToByteArray` writes `?` for one on the
 * JVM and U+FFFD elsewhere.
 */
@InternalKernApi
public fun String.encodeUtf8(): ByteArray {
    if (!hasUnpairedSurrogate()) return encodeToByteArray()
    val bytes = ByteArray(utf8Size())
    var size = 0
    var index = 0
    while (index < length) {
        val char = this[index]
        val isPair = char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()
        if (char.isSurrogate() && !isPair) {
            bytes[size] = (0xE0 or (char.code shr 12)).toByte()
            bytes[size + 1] = (0x80 or (char.code shr 6 and 0x3F)).toByte()
            bytes[size + 2] = (0x80 or (char.code and 0x3F)).toByte()
            size += SURROGATE_BYTES
            index++
            continue
        }
        // Up to the next surrogate that may be unpaired, for the platform to encode.
        val start = index
        index += if (isPair) 2 else 1
        while (index < length && !this[index].isSurrogate()) index++
        val valid = encodeToByteArray(start, index)
        valid.copyInto(bytes, size)
        size += valid.size
    }
    return bytes
}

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
            // Any other char, an unpaired surrogate included, takes three.
            else -> 3
        }
        index++
    }
    return size
}
