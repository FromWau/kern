package com.fromwau.kern.number

/**
 * This text, a C hex float after its `0x`, as the nearest double, a tie to the even one, as glibc's `strtod` and Go's
 * `strconv.ParseFloat` round it. `String.toDouble()` reads a hex float on the JVM and native targets but not on JS or
 * Wasm; this reads it alike on every target.
 *
 * ```kotlin
 * "1.8p1".hexFloatToDoubleOrNull()  // 3.0
 * "1A".hexFloatToDoubleOrNull()     // 26.0, the binary exponent being optional
 * "1p".hexFloatToDoubleOrNull()     // null
 * ```
 *
 * The text is hex digits with at most one point, at least one digit, then optionally `p` or `P` and a decimal exponent
 * with an optional sign, which may be of any length. Past the largest double the answer is infinity, and at or below
 * half the smallest it is zero, as `strtod` answers. Anything else is null: the `0x`, a sign, blanks and `inf` or
 * `nan` are the caller's to read.
 */
public fun String.hexFloatToDoubleOrNull(): Double? {
    val exponentAt = indexOfFirst { it == 'p' || it == 'P' }
    val mantissa = if (exponentAt < 0) this else substring(0, exponentAt)
    if (!isHexMantissa(mantissa)) return null
    // Clamped past where it could change the answer: no mantissa this long reaches a double from further away.
    val limit = 4L * mantissa.length + EXPONENT_MARGIN
    val written = if (exponentAt < 0) {
        0L
    } else {
        clampedExponent(substring(exponentAt + 1), limit) ?: return null
    }
    return nearestDouble(mantissa, written)
}

private fun isHexMantissa(text: String): Boolean =
    text.count { it == '.' } <= 1 && text.any { it != '.' } && text.all { it == '.' || it.isHexDigit() }

private fun Char.isHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/** A signed decimal exponent clamped to plus or minus [limit], or null when [text] is not one. */
private fun clampedExponent(
    text: String,
    limit: Long,
): Long? {
    val negative = text.startsWith('-')
    val digits = if (negative || text.startsWith('+')) text.substring(1) else text
    if (digits.isEmpty() || !digits.all { it in '0'..'9' }) return null
    var value = 0L
    for (c in digits) value = minOf(value * 10 + (c - '0'), limit)
    return if (negative) -value else value
}

/** The hex [mantissa] times 2 to the [written], rounded to the nearest double, a tie to the even one. */
private fun nearestDouble(
    mantissa: String,
    written: Long,
): Double {
    // The value is kept * 2^exponent, plus something below kept's last bit when a dropped digit was not zero.
    var kept = 0L
    var exponent = written
    var droppedNonZero = false
    var afterPoint = false
    for (c in mantissa) {
        if (c == '.') {
            afterPoint = true
            continue
        }
        val digit = c.digitToInt(16)
        when {
            kept == 0L && digit == 0 -> if (afterPoint) exponent -= 4
            // 60 bits kept: more than the 53 a double holds plus the bits that decide its rounding.
            kept < 1L shl 56 -> {
                kept = kept * 16 + digit
                if (afterPoint) exponent -= 4
            }
            else -> {
                if (digit != 0) droppedNonZero = true
                if (!afterPoint) exponent += 4
            }
        }
    }
    if (kept == 0L) return 0.0
    val highest = exponent + (Long.SIZE_BITS - kept.countLeadingZeroBits()) - 1
    if (highest > MAX_EXPONENT) return Double.POSITIVE_INFINITY
    // The last bit a double keeps: 52 below the highest, but never below the smallest subnormal's.
    val last = maxOf(highest - SIGNIFICAND_BITS, MIN_SUBNORMAL_EXPONENT)
    var significand = roundedShift(kept, last - exponent, droppedNonZero)
    var lastBit = last
    if (significand == 1L shl (SIGNIFICAND_BITS + 1)) {
        significand = significand shr 1
        lastBit++
    }
    if (significand < 1L shl SIGNIFICAND_BITS) return Double.fromBits(significand)
    val biased = lastBit + SIGNIFICAND_BITS + EXPONENT_BIAS
    if (biased >= MAX_BIASED_EXPONENT) return Double.POSITIVE_INFINITY
    return Double.fromBits((biased shl SIGNIFICAND_BITS) or (significand - (1L shl SIGNIFICAND_BITS)))
}

/** [value] shifted right by [shift] bits, rounded to nearest and a tie to even; [below] is a nonzero bit under it. */
private fun roundedShift(
    value: Long,
    shift: Long,
    below: Boolean,
): Long {
    if (shift <= 0) return value shl (-shift).toInt()
    // value holds at most 60 bits, so it is under half of anything shifted this far.
    if (shift >= Long.SIZE_BITS - 1) return 0L
    val bits = shift.toInt()
    val result = value ushr bits
    val rest = value and ((1L shl bits) - 1)
    val half = 1L shl (bits - 1)
    val up = rest > half || rest == half && (below || result and 1L == 1L)
    return if (up) result + 1 else result
}

private const val SIGNIFICAND_BITS = 52
private const val EXPONENT_BIAS = 1023L
private const val MAX_EXPONENT = 1023L
private const val MAX_BIASED_EXPONENT = 2047L
private const val MIN_SUBNORMAL_EXPONENT = -1074L

// Beyond the 1,074 + 1,024 bits from the smallest double to past the largest, with room for the 60 kept bits.
private const val EXPONENT_MARGIN = 2_200L
