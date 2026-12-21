package com.fromwau.kern.number

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HexFloatTest {
    // Each expected value is the bits glibc 2.44's strtod answers for the text with 0x in front.
    @Test
    fun `a hex float rounds to the nearest double as glibc strtod does`() {
        mapOf(
            "1.fffffffffffffp1023" to 0x7FEFFFFFFFFFFFFF,
            "1.fffffffffffff8p1023" to 0x7FF0000000000000,
            "1p1024" to 0x7FF0000000000000,
            "1p99999999999" to 0x7FF0000000000000,
            "1p-1074" to 0x0000000000000001,
            "1p-1075" to 0x0000000000000000,
            "1.8p-1075" to 0x0000000000000001,
            "1p-1076" to 0x0000000000000000,
            "1p-99999999999" to 0x0000000000000000,
            "0.0000000000001p-1022" to 0x0000000000000001,
            "1.00000000000008p0" to 0x3FF0000000000000,
            "1.00000000000018p0" to 0x3FF0000000000002,
            "1.000000000000080000001p0" to 0x3FF0000000000001,
            "123456789abcdef0123p0" to 0x44723456789ABCDF,
            "0000.0001p4" to 0x3F30000000000000,
            "0p0" to 0x0000000000000000,
        ).forEach { (val text = key, val bits = value) ->
            assertEquals(Double.fromBits(bits), text.hexFloatToDoubleOrNull(), "0x$text")
        }
    }

    @Test
    fun `the binary exponent and the point are optional and either case reads`() {
        assertEquals(26.0, "1A".hexFloatToDoubleOrNull())
        assertEquals(26.0, "1a".hexFloatToDoubleOrNull())
        assertEquals(0.5, ".8".hexFloatToDoubleOrNull())
        assertEquals(1.0, "1.".hexFloatToDoubleOrNull())
        assertEquals(8.0, "1P3".hexFloatToDoubleOrNull())
        assertEquals(3.0, "1.8p+1".hexFloatToDoubleOrNull())
        assertEquals(0.75, "1.8p-1".hexFloatToDoubleOrNull())
    }

    @Test
    fun `many leading zeros after the point move the exponent with no limit`() {
        val zeros = "0".repeat(300)
        // 16^-301 * 2^1204 = 1.
        assertEquals(1.0, "0.${zeros}1p1204".hexFloatToDoubleOrNull())
        // 2^-1204 * 2^100 is far below the smallest double, though the written exponent alone is in range.
        assertEquals(0.0, "0.${zeros}1p100".hexFloatToDoubleOrNull())
        // 2^-120004 * 2^200000 is past the largest double, as glibc's strtod reads it, however far 200,000 is.
        assertEquals(Double.POSITIVE_INFINITY, "0.${"0".repeat(30_000)}1p200000".hexFloatToDoubleOrNull())
    }

    @Test
    fun `text that is not a hex float is null`() {
        listOf("", ".", "p1", "1p", "1p+", "1p-", "1pa", "g", "1.2.3", "1p1.5", " 1", "1 ", "0x1", "-1", "+1", "1x5")
            .forEach { text -> assertNull(text.hexFloatToDoubleOrNull(), "`$text`") }
    }
}
