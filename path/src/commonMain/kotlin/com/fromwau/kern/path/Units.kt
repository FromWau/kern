package com.fromwau.kern.path

import com.fromwau.kern.text.decodeUtf8

/** How many units a surrogate's three-byte form takes. */
internal const val SURROGATE_SIZE = 3

private const val SURROGATE_LEAD = 0xED
private val LEAD_SURROGATE_SECOND = 0xA0..0xAF
private val TRAIL_SURROGATE_SECOND = 0xB0..0xBF
private val CONTINUATION = 0x80..0xBF

/**
 * This text as generalised UTF-8: a pair as its four-byte form and a lone surrogate as its three-byte form, never as
 * U+FFFD or `?`, so two different strings are never one name. On Windows this is WTF-8.
 */
internal fun String.toUnits(): ByteArray {
    val units = ByteArray(length * SURROGATE_SIZE)
    var size = 0
    var index = 0
    while (index < length) {
        val char = this[index]
        val code = if (char.isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) {
            index++
            0x10000 + (char.code - 0xD800 shl 10) + (this[index].code - 0xDC00)
        } else {
            char.code
        }
        size = units.putCodePoint(size, code)
        index++
    }
    return units.copyOf(size)
}

/** The text these units spell, or null when they are not valid UTF-8; a surrogate's three-byte form is not valid. */
internal fun ByteArray.exactTextOrNull(): String? {
    var index = 0
    while (index < size) {
        val length = sequenceLengthAt(index)
        if (length == 0 || isSurrogateAt(index)) return null
        index += length
    }
    return decodeUtf8()
}

/** Whether these units are WTF-8: generalised UTF-8 in which a lead surrogate is never directly followed by a trail. */
internal fun ByteArray.isWellFormedWtf8(): Boolean {
    var index = 0
    while (index < size) {
        val length = sequenceLengthAt(index)
        if (length == 0) return false
        if (isLeadSurrogateAt(index) && isTrailSurrogateAt(index + SURROGATE_SIZE)) return false
        index += length
    }
    return true
}

/** Whether [flavour] refuses these units as not WTF-8, which only Windows does. */
internal fun ByteArray.isRefusedAsNotWtf8(flavour: Flavour): Boolean = flavour == Flavour.Windows && !isWellFormedWtf8()

/** The UTF-16 these WTF-8 units spell, each lone surrogate kept and each ill-formed part one U+FFFD. */
internal fun ByteArray.wtf8ToUtf16(): String {
    val text = StringBuilder(size)
    var start = 0
    var index = 0
    // A surrogate's lead byte ED is never a continuation, so cutting there splits no well-formed sequence.
    while (index < size) {
        if (isSurrogateAt(index)) {
            text.append(decodeUtf8(start, index)).append(codePointAt(index, SURROGATE_SIZE).toChar())
            index += SURROGATE_SIZE
            start = index
        } else {
            index++
        }
    }
    return text.append(decodeUtf8(start, size)).toString()
}

/** The lead surrogate these units end with, or null. */
internal fun ByteArray.trailingLeadSurrogateOrNull(): Char? {
    val index = size - SURROGATE_SIZE
    return if (index >= 0 && isLeadSurrogateAt(index)) codePointAt(index, SURROGATE_SIZE).toChar() else null
}

/** The trail surrogate these units start with, or null. */
internal fun ByteArray.leadingTrailSurrogateOrNull(): Char? =
    if (isTrailSurrogateAt(0)) codePointAt(0, SURROGATE_SIZE).toChar() else null

/**
 * Valid UTF-8 as its text, a backslash as `\\`, and each other byte as `\xHH`, so two different byte strings never print
 * alike. A surrogate's three-byte form is `\u{hhhh}` with [surrogatesAsCodePoints], as WTF-8 spells a lone surrogate,
 * else three `\xHH`.
 */
internal fun ByteArray.escapedBytes(surrogatesAsCodePoints: Boolean): String {
    val text = StringBuilder(size)
    var start = 0
    var index = 0
    while (index < size) {
        val length = sequenceLengthAt(index)
        val surrogate = isSurrogateAt(index)
        if (length != 0 && !surrogate && unitAt(index) != BACKSLASH) {
            index += length
            continue
        }
        text.append(decodeUtf8(start, index))
        when {
            surrogate && surrogatesAsCodePoints -> {
                text.append("\\u{").append(codePointAt(index, SURROGATE_SIZE).toString(16)).append("}")
                index += SURROGATE_SIZE
            }
            unitAt(index) == BACKSLASH -> {
                text.append("\\\\")
                index++
            }
            else -> {
                text.append("\\x").append(unitAt(index).toString(16).uppercase().padStart(2, '0'))
                index++
            }
        }
        start = index
    }
    return text.append(decodeUtf8(start, size)).toString()
}

private const val BACKSLASH = '\\'.code

private fun ByteArray.unitAt(index: Int): Int = this[index].toInt() and 0xFF

/** The length of the sequence at [index] spelling one code point, a surrogate's three-byte form included, else 0. */
private fun ByteArray.sequenceLengthAt(index: Int): Int {
    val lead = unitAt(index)
    (val length, val second) = when (lead) {
        in 0x00..0x7F -> return 1
        in 0xC2..0xDF -> SequenceShape(2, CONTINUATION)
        0xE0 -> SequenceShape(3, 0xA0..0xBF)
        in 0xE1..0xEF -> SequenceShape(3, CONTINUATION)
        0xF0 -> SequenceShape(4, 0x90..0xBF)
        in 0xF1..0xF3 -> SequenceShape(4, CONTINUATION)
        0xF4 -> SequenceShape(4, 0x80..0x8F)
        else -> return 0
    }
    if (index + length > size || unitAt(index + 1) !in second) return 0
    for (next in index + 2 until index + length) {
        if (unitAt(next) !in CONTINUATION) return 0
    }
    return length
}

/** A UTF-8 sequence's byte count by its lead byte, and the range its second byte must fall in. */
private data class SequenceShape(val length: Int, val second: IntRange)

private fun ByteArray.isSurrogateAt(index: Int): Boolean = isLeadSurrogateAt(index) || isTrailSurrogateAt(index)

private fun ByteArray.isLeadSurrogateAt(index: Int): Boolean = isSurrogateFormAt(index, LEAD_SURROGATE_SECOND)

private fun ByteArray.isTrailSurrogateAt(index: Int): Boolean = isSurrogateFormAt(index, TRAIL_SURROGATE_SECOND)

private fun ByteArray.isSurrogateFormAt(
    index: Int,
    second: IntRange,
): Boolean = index + SURROGATE_SIZE <= size &&
    unitAt(index) == SURROGATE_LEAD &&
    unitAt(index + 1) in second &&
    unitAt(index + 2) in CONTINUATION

/** The code point of the well-formed [length]-byte sequence at [index]. */
private fun ByteArray.codePointAt(
    index: Int,
    length: Int,
): Int {
    // The lead carries the bits after its prefix of `length` ones and a zero.
    var code = if (length == 1) unitAt(index) else unitAt(index) and (0x7F shr length)
    for (next in index + 1 until index + length) code = code shl 6 or (unitAt(next) and 0x3F)
    return code
}

/** Writes [code] as generalised UTF-8 at [index] and answers the index after it. */
private fun ByteArray.putCodePoint(
    index: Int,
    code: Int,
): Int {
    val length = when {
        code < 0x80 -> 1
        code < 0x800 -> 2
        code < 0x10000 -> 3
        else -> 4
    }
    if (length == 1) {
        this[index] = code.toByte()
        return index + 1
    }
    // The lead is `length` ones then a zero, as UTF-8's leads are.
    this[index] = ((0xFF00 shr length) or (code shr (6 * (length - 1)))).toByte()
    for (offset in 1 until length) {
        this[index + offset] = (0x80 or ((code shr (6 * (length - 1 - offset))) and 0x3F)).toByte()
    }
    return index + length
}
