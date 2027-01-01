package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val ROOM = 1_000

class PiecesTest {
    @Test
    fun `a short text is handed on as it is`() {
        assertEquals(listOf("scan complete\nall of it\n"), pieces("scan complete\nall of it\n"))
        assertEquals(listOf(""), pieces(""))
    }

    @Test
    fun `a text that just fits stays whole and one byte more is cut`() {
        assertEquals(listOf("a".repeat(ROOM)), pieces("a".repeat(ROOM)))
        assertEquals(listOf("a".repeat(ROOM), "b"), pieces("a".repeat(ROOM) + "b"))
    }

    @Test
    fun `a long text is cut at line breaks and loses no line`() {
        val lines = List(500) { "\tat com.example.Scanner.step$it(Scanner.kt:$it)" }

        val pieces = pieces(lines.joinToString("\n"))

        assertEquals(lines, pieces.flatMap { it.split("\n") })
        assertTrue(pieces.all { it.encodeToByteArray().size <= ROOM })
        // Full but for less than a line, so no more entries than needed.
        assertTrue(pieces.dropLast(1).all { it.length > ROOM - 60 })
    }

    @Test
    fun `a line break right after a full piece is where it is cut`() {
        val full = "a".repeat(ROOM)

        assertEquals(listOf(full, "b"), pieces("$full\nb"))
        assertEquals(listOf(full), pieces("$full\n"))
    }

    @Test
    fun `blank lines around a cut stay`() {
        val full = "a".repeat(ROOM)

        assertEquals(listOf(full, "\nb"), pieces("$full\n\nb"))
        assertEquals(listOf("\n" + "a".repeat(ROOM - 1), "a"), pieces("\n$full"))
    }

    @Test
    fun `the size is counted in bytes`() {
        val text = "\u65E5".repeat(ROOM)

        val pieces = pieces(text)

        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.all { it.encodeToByteArray().size <= ROOM })
    }

    @Test
    fun `a NUL counts as the two bytes logcat is handed`() {
        assertEquals(listOf(ROOM / 2, ROOM / 2), pieces("\u0000".repeat(ROOM)).map { it.length })
    }

    @Test
    fun `no cut goes through a surrogate pair`() {
        for (before in 0..6) {
            val text = "a".repeat(before) + "\uD83D\uDE00".repeat(ROOM)

            val pieces = pieces(text)

            assertEquals(text, pieces.joinToString(""))
            assertTrue(pieces.none { it.first().isLowSurrogate() || it.last().isHighSurrogate() })
        }
    }

    private fun pieces(text: String): List<String> = buildList { writeInPieces(text, ROOM) { add(it) } }
}
