package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class WithPermissionsTest {
    private class Opened {
        val modes = mutableListOf<Int>()
        var closed = false
    }

    @Test
    fun `permissions given are set on what was opened and it stays open`() {
        val opened = Opened()

        val kept = opened.withPermissions(
            OWNER_READ_WRITE,
            setMode = { file, bits ->
                file.modes += bits
                null
            },
            close = { it.closed = true },
        )

        assertSame(opened, kept)
        assertEquals(listOf(OWNER_READ_WRITE), opened.modes)
        assertEquals(false, opened.closed)
    }

    @Test
    fun `without permissions no mode is set`() {
        val opened = Opened()

        val _ = opened.withPermissions(
            null,
            setMode = { _, _ -> error("asked to set a mode") },
            close = { it.closed = true },
        )

        assertEquals(false, opened.closed)
    }

    @Test
    fun `a mode that cannot be set closes what was opened and throws why`() {
        val opened = Opened()
        val why = Exception("refused")

        val thrown = assertFailsWith<Exception> {
            opened.withPermissions(OWNER_READ_WRITE, setMode = { _, _ -> why }, close = { it.closed = true })
        }

        assertSame(why, thrown)
        assertEquals(true, opened.closed)
    }
}
