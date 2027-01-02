package com.fromwau.kern.terminal

/**
 * Whether this code point prints, as glibc's `iswprint` answers in a UTF-8 locale and so as GNU coreutils decides what
 * to escape: C0 and C1 controls, DEL, the line and paragraph separators, surrogates, noncharacters and unassigned
 * code points do not. Unassigned is read from the platform's Unicode data for the Basic Multilingual Plane, which can
 * lag or lead glibc's by a Unicode version; past it only noncharacters count.
 */
internal fun Int.isPrintable(): Boolean = when {
    // First, as nearly all text is ASCII and needs no lookup.
    this < 0x7F -> this >= 0x20
    this <= 0x9F -> false
    this == 0x2028 || this == 0x2029 -> false
    this in 0xD800..0xDFFF -> false
    this in 0xFDD0..0xFDEF || (this and 0xFFFE) == 0xFFFE -> false
    this < 0x10000 -> toChar().category != CharCategory.UNASSIGNED
    else -> true
}

/** Writes this code point as GNU does: a C escape such as `\n` where C has one, else each UTF-8 byte in octal. */
internal fun Int.escapeInto(out: StringBuilder) {
    val letter = when (this) {
        0x07 -> 'a'
        0x08 -> 'b'
        0x09 -> 't'
        0x0A -> 'n'
        0x0B -> 'v'
        0x0C -> 'f'
        0x0D -> 'r'
        else -> null
    }
    if (letter != null) {
        out.append('\\').append(letter)
        return
    }
    // By hand, as a text and an array made for each character took most of the time of a text full of them.
    when {
        this < 0x80 -> out.appendOctal(this)
        this < 0x800 -> {
            out.appendOctal(0xC0 or (this shr 6))
            out.appendFollowing(this)
        }
        this < 0x10000 -> {
            out.appendOctal(0xE0 or (this shr 12))
            out.appendFollowing(this shr 6)
            out.appendFollowing(this)
        }
        else -> {
            out.appendOctal(0xF0 or (this shr 18))
            out.appendFollowing(this shr 12)
            out.appendFollowing(this shr 6)
            out.appendFollowing(this)
        }
    }
}

/** Writes the UTF-8 byte that follows the first one and holds the lowest six bits of [bits]. */
private fun StringBuilder.appendFollowing(bits: Int) = appendOctal(0x80 or (bits and 0x3F))

private fun StringBuilder.appendOctal(byte: Int) {
    append('\\').append('0' + (byte shr 6)).append('0' + (byte shr 3 and 7)).append('0' + (byte and 7))
}

/** This text's code points; a lone surrogate stands for itself. */
internal fun String.codePointList(): List<Int> {
    val points = ArrayList<Int>(length)
    forEachPoint { points += it }
    return points
}

/** Calls [action] with each of this text's code points in order; a lone surrogate stands for itself. */
internal inline fun String.forEachPoint(action: (Int) -> Unit) {
    var index = 0
    while (index < length) {
        val high = this[index]
        val low = if (index + 1 < length) this[index + 1] else Char.MIN_VALUE
        if (high.isHighSurrogate() && low.isLowSurrogate()) {
            action(0x10000 + ((high.code - 0xD800) shl 10) + (low.code - 0xDC00))
            index += 2
        } else {
            action(high.code)
            index += 1
        }
    }
}

internal fun StringBuilder.appendPoint(point: Int) {
    if (point < 0x10000) {
        append(point.toChar())
        return
    }
    val offset = point - 0x10000
    append((0xD800 + (offset shr 10)).toChar())
    append((0xDC00 + (offset and 0x3FF)).toChar())
}
