@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class BufferNodeTest {
    @Test
    fun `a Buffer from Node keeps bytes that are not UTF-8`() {
        val name = bufferOf("636166e9").toOsString()

        assertContentEquals(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()), name.units)
    }

    @Test
    fun `a path crosses to a Buffer and back unchanged`() {
        val path = Path(OsString.fromSystemBytes(byteArrayOf(0x2F, 0x74, 0x2F, 0xE9.toByte(), 0x2F)))

        val buffer = path.toNodeBuffer()

        assertEquals(5, buffer.length)
        assertContentEquals(path.units, buffer.toKernPath().units)
    }

    @Test
    fun `writing into the Buffer leaves the path unchanged`() {
        val path = Path(OsString("abc"))

        overwriteFirstByte(path.toNodeBuffer())

        assertEquals("abc", path.toStringOrNull())
    }

    @Test
    fun `the empty path is an empty Buffer`() {
        val buffer = Path(OsString("")).toNodeBuffer()

        assertEquals(0, buffer.length)
        assertContentEquals(ByteArray(0), buffer.toKernPath().units)
    }
}

private fun bufferOf(hex: String): NodeBuffer = js("Buffer.from(hex, 'hex')")

private fun overwriteFirstByte(buffer: NodeBuffer): Unit = js("buffer[0] = 0x7a")
