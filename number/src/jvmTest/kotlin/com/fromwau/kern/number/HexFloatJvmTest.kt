package com.fromwau.kern.number

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class HexFloatJvmTest {
    // The JDK reads a hex float exactly and rounds it to nearest even, as strtod does.
    @Test
    fun `random hex floats read as the JDK reads them`() {
        val random = Random(115)
        repeat(20_000) {
            val text = randomHexFloat(random)
            val expected = java.lang.Double.parseDouble("0x${text.withExponent()}")
            assertEquals(expected, text.hexFloatToDoubleOrNull(), "0x$text")
        }
    }

    private fun randomHexFloat(random: Random): String {
        val whole = randomHexDigits(random, random.nextInt(0, 20))
        // At least one digit in all.
        val fraction = randomHexDigits(random, random.nextInt(if (whole.isEmpty()) 1 else 0, 20))
        val mantissa = if (fraction.isEmpty() && random.nextBoolean()) whole else "$whole.$fraction"
        val exponent = when (random.nextInt(4)) {
            0 -> ""
            1 -> "p${random.nextInt(-1100, 1100)}"
            2 -> "p${random.nextInt(-1150, -1000)}"
            else -> "p+${random.nextInt(950, 1050)}"
        }
        return mantissa + exponent
    }

    private fun randomHexDigits(
        random: Random,
        count: Int,
    ): String = String(CharArray(count) { "0123456789abcdef"[random.nextInt(16)] })

    // The JDK needs the binary exponent that strtod may leave out.
    private fun String.withExponent(): String = if ('p' in this) this else "${this}p0"
}
