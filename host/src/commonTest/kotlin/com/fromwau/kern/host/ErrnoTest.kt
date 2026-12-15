package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ErrnoTest {
    @Test
    fun `each errno this platform numbers is found by its number`() {
        val numbered = Errno.entries.filter { it.valueHere() != null }
        assertEquals(numbered, numbered.map { Errno.hereOrNull(checkNotNull(it.valueHere())) })
    }

    @Test
    fun `a number kern does not name finds no errno`() = assertNull(Errno.hereOrNull(-1))

    @Test
    fun `each errno is found by its name and an unknown name finds none`() {
        assertEquals(Errno.entries, Errno.entries.map { Errno.namedOrNull(it.name) })
        assertNull(Errno.namedOrNull("ENOTANAME"))
    }

    @Test
    fun `Linux numbers a cross-device rename and too many links and has no ENOTCAPABLE`() = assertEquals(
        listOf(18, 31, null),
        listOf(Errno.EXDEV.linux, Errno.EMLINK.linux, Errno.ENOTCAPABLE.linux),
    )

    @Test
    fun `EILSEQ is 84 on Linux`() = assertEquals(84, Errno.EILSEQ.linux)
}
