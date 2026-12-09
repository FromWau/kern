package com.fromwau.kern.socket

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class SocketAddressTest {
    @Test
    fun `a socket path is its UTF-8 bytes and a NUL`() {
        assertContentEquals(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 0), socketPathBytes("ab"))
        assertContentEquals("é".encodeToByteArray() + 0, socketPathBytes("é"))
    }

    @Test
    fun `a socket path fits with its NUL in 108 bytes and no more`() {
        assertContentEquals("s".repeat(107).encodeToByteArray() + 0, socketPathBytes("s".repeat(107)))
        assertNull(socketPathBytes("s".repeat(108)))
        assertNull(socketPathBytes("é".repeat(54)))
    }
}
