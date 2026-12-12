package com.fromwau.kern.terminal

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Widths as glibc 2.44's `wcwidth` gives them under C.UTF-8, a character that does not print counting one, and emoji
 * sequences as Rust's unicode-width 0.2.3 counts them; the emoji cases are that crate's own test examples.
 */
class DisplayColumnsTest {

    @Test
    fun `an emoji modifier sequence takes two`() {
        assertEquals(2, "👍🏽".displayColumns())
        assertEquals(2, "👪🏻".displayColumns())
        assertEquals(2, "🏻".displayColumns())
        assertEquals(4, "👪‍‍🏻".displayColumns())
    }

    @Test
    fun `a well formed emoji ZWJ sequence takes two`() {
        assertEquals(2, "👨‍👩‍👧".displayColumns())
        assertEquals(2, "👩‍🔬".displayColumns())
        assertEquals(2, "🧑‍🤝‍🧑".displayColumns())
        assertEquals(2, "👨🏽‍💻".displayColumns())
        assertEquals(2, "🏳️‍🌈".displayColumns())
        assertEquals(2, "*️⃣‍👪".displayColumns())
    }

    @Test
    fun `a ZWJ sequence that is not well formed counts per code point`() {
        assertEquals(3, "👪‍a".displayColumns())
        assertEquals(2, "a‍a".displayColumns())
        assertEquals(4, "👨‍‍👩".displayColumns())
        assertEquals(3, "*⃣‍👪".displayColumns())
        assertEquals(3, "a‍🏴${tags("gbwls")}".displayColumns())
    }

    @Test
    fun `an emoji presentation sequence takes two`() {
        assertEquals(2, "❤️".displayColumns())
        assertEquals(2, "#️".displayColumns())
        assertEquals(4, "a#️a".displayColumns())
        assertEquals(2, "*️⃣".displayColumns())
        assertEquals(2, "Ⓜ️".displayColumns())
    }

    @Test
    fun `a variation selector after a character without an emoji style changes nothing`() {
        assertEquals(1, "a️".displayColumns())
        assertEquals(1, "🜀️".displayColumns())
        assertEquals(1, "*́️".displayColumns())
        assertEquals(1, "*‍️".displayColumns())
        assertEquals(1, "*︎️".displayColumns())
    }

    @Test
    fun `a text presentation sequence of an emoji shown wide takes one`() {
        assertEquals(1, "♈︎".displayColumns())
        assertEquals(1, "⌚︎".displayColumns())
        assertEquals(1, "♈︎️".displayColumns())
        assertEquals(2, "♈️︎".displayColumns())
        assertEquals(2, "♈́︎".displayColumns())
        assertEquals(2, "♈‍︎".displayColumns())
    }

    @Test
    fun `a text presentation sequence keeps the width of any other character`() {
        assertEquals(1, "❤︎".displayColumns())
        assertEquals(1, "a︎".displayColumns())
        assertEquals(0, "́︎".displayColumns())
        assertEquals(2, "🈚︎".displayColumns())
        assertEquals(2, "𘐀︎".displayColumns())
    }

    @Test
    fun `a flag takes two`() {
        assertEquals(2, "🇮🇱".displayColumns())
        assertEquals(6, "🇮🇱🕊️🇵🇸".displayColumns())
        assertEquals(2, "🏴${tags("gbwls")}".displayColumns())
    }

    @Test
    fun `a flag joins a ZWJ sequence only as a whole pair`() {
        assertEquals(2, "🇵🇸‍🕊️‍🇮🇱".displayColumns())
        assertEquals(4, "🇮🇱‍🕊️‍‍🇵🇸".displayColumns())
        assertEquals(2, "🇦🇦‍🇦🇦".displayColumns())
        assertEquals(3, "🇦🇦‍🇦🇦🇦".displayColumns())
        assertEquals(4, "🇦🇦‍‍🇦🇦".displayColumns())
        assertEquals(5, "🇦🇦‍🇦‍🇦🇦".displayColumns())
        assertEquals(2, "🇦🇦‍🇦🇦‍🇦🇦".displayColumns())
        assertEquals(5, "🇦🇦‍🇦🇦🇦‍🇦🇦".displayColumns())
        assertEquals(4, "🇦🇦‍🇦🇦🇦🇦‍🇦🇦".displayColumns())
        assertEquals(7, "🇦🇦‍🇦🇦🇦🇦🇦‍🇦🇦".displayColumns())
    }

    @Test
    fun `a lone regional indicator takes one before a ZWJ sequence`() {
        assertEquals(3, "🇦👪‍🏿".displayColumns())
        assertEquals(
            3,
            "🇦👪‍🏿‍👪🏻‍Ⓜ️‍*️‍🇦🇦‍🏴${tags("gbwls")}‍👪".displayColumns(),
        )
    }

    @Test
    fun `a tag flag joins a ZWJ sequence when its tags name a subdivision`() {
        assertEquals(2, "🏴${tags("gbeng")}‍🏴${tags("gbsct")}‍🏴${tags("gbwls")}".displayColumns())
        assertEquals(2, "🏴${tags("ccc")}‍Ⓜ️".displayColumns())
        assertEquals(2, "🏴${tags("cccccc")}‍Ⓜ️".displayColumns())
        assertEquals(2, "🏴${tags("111")}‍Ⓜ️".displayColumns())
        assertEquals(2, "🏴${tags("111cccc")}‍Ⓜ️".displayColumns())
        assertEquals(2, "🏴‍Ⓜ️".displayColumns())
    }

    @Test
    fun `a tag flag with tags naming no subdivision counts per code point in a ZWJ sequence`() {
        assertEquals(4, "🏴${tags("")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴${tags("cc")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴${tags("ccccccc")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴${tags("11")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴${tags("1111")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴${tags("111ccccc")}‍Ⓜ️".displayColumns())
        assertEquals(4, "🏴󠁣‍Ⓜ️".displayColumns())
    }

    @Test
    fun `text around an emoji sequence keeps its own width`() {
        assertEquals(6, "日本 x".displayColumns())
        assertEquals(5, "a👍🏽日".displayColumns())
        assertEquals(4, "👨‍👩‍👧‍👦 x".displayColumns())
    }

    @Test
    fun `a letter takes one column`() {
        assertEquals(3, "abc".displayColumns())
        assertEquals(2, "éü".displayColumns())
    }

    @Test
    fun `a character East Asian scripts write wide takes two`() {
        assertEquals(4, "日本".displayColumns())
        assertEquals(2, "\u3000".displayColumns())
        assertEquals(2, "\uFF21".displayColumns())
        assertEquals(2, "\u1100".displayColumns())
        assertEquals(2, "\u231A".displayColumns())
    }

    @Test
    fun `a wide character outside the basic plane takes two`() {
        assertEquals(2, "\uD83D\uDE00".displayColumns())
        assertEquals(2, "\uD83E\uDDFF".displayColumns())
        assertEquals(2, "\uD840\uDC00".displayColumns())
    }

    @Test
    fun `a combining mark and a zero width character take none`() {
        assertEquals(1, "e\u0301".displayColumns())
        assertEquals(0, "\u200B".displayColumns())
    }

    @Test
    fun `a soft hyphen and a character that does not print take one`() {
        assertEquals(1, "\u00AD".displayColumns())
        assertEquals(1, "\t".displayColumns())
    }

    @Test
    fun `a narrow or zero width character outside the basic plane takes one or none`() {
        assertEquals(1, "\uD835\uDC00".displayColumns())
        assertEquals(0, "\uD834\uDD67".displayColumns())
    }

    // Built from its code: Kotlin/JS writes a lone surrogate followed by more text into its output as `?`.
    @Test
    fun `a lone surrogate takes one`() {
        assertEquals(2, "${Char(0xD83D)}x".displayColumns())
    }

    /** The tag characters spelling [spec] (lowercase letters and digits), then CANCEL TAG, as a tag flag ends. */
    private fun tags(spec: String): String = spec
        .map { "${Char(0xDB40)}${Char(0xDC00 + it.code)}" }
        .joinToString("", postfix = "󠁿")
}
