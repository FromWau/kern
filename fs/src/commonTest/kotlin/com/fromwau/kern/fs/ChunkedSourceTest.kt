package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

class ChunkedSourceTest {
    private val asked = mutableListOf<Int>()
    private var closes = 0

    /** A source over [content] read [chunkBytes] at most at once, recording each size asked for. */
    private fun sourceOf(
        content: ByteArray,
        chunkBytes: Int = 4,
    ): ChunkedSource {
        var offset = 0
        return ChunkedSource(
            chunkBytes,
            readOnce = { chunk, size ->
                asked += size
                val count = minOf(size, content.size - offset)
                content.copyInto(chunk, 0, offset, offset + count)
                offset += count
                count
            },
            readInfo = { error("not asked") },
            onClose = { closes++ },
        )
    }

    @Test
    fun `a read asks for no more than the chunk or the byte count`() {
        val source = sourceOf("abcdefg".encodeToByteArray())
        val sink = Buffer()

        assertEquals(4L, source.readAtMostTo(sink, 100))
        assertEquals(2L, source.readAtMostTo(sink, 2))

        assertEquals(listOf(4, 2), asked)
        assertEquals("abcdef", sink.readByteArray().decodeToString())
    }

    @Test
    fun `a read of zero bytes answers zero without reading`() {
        val source = sourceOf("abc".encodeToByteArray())

        assertEquals(0L, source.readAtMostTo(Buffer(), 0))
        assertEquals(emptyList(), asked)
    }

    @Test
    fun `a read at the end answers -1`() {
        val source = sourceOf(ByteArray(0))

        assertEquals(-1L, source.readAtMostTo(Buffer(), 10))
    }

    @Test
    fun `a negative byte count is refused`() {
        assertFailsWith<IllegalArgumentException> { sourceOf(ByteArray(0)).readAtMostTo(Buffer(), -1) }
    }

    @Test
    fun `close runs once and a read after it is refused`() {
        val source = sourceOf("abc".encodeToByteArray())

        source.close()
        source.close()

        assertEquals(1, closes)
        assertFailsWith<IllegalStateException> { source.readAtMostTo(Buffer(), 1) }
    }
}
