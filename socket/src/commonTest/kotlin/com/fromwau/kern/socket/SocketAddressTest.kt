package com.fromwau.kern.socket

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

class SocketAddressTest {
    @Test
    fun `a socket path is its bytes and a NUL`() {
        assertContentEquals(byteArrayOf('a'.code.toByte(), 'b'.code.toByte(), 0), socketPathBytes(Path("ab")))
        assertContentEquals("é".encodeToByteArray() + 0, socketPathBytes(Path("é")))
        val notUtf8 = byteArrayOf('s'.code.toByte(), 0xE9.toByte())
        OsString.fromEncodedBytesOrNull(notUtf8)?.let { assertContentEquals(notUtf8 + 0, socketPathBytes(Path(it))) }
    }

    @Test
    fun `a socket path fits with its NUL in 108 bytes and no more`() {
        assertContentEquals("s".repeat(107).encodeToByteArray() + 0, socketPathBytes(Path("s".repeat(107))))
        assertNull(socketPathBytes(Path("s".repeat(108))))
        assertNull(socketPathBytes(Path("é".repeat(54))))
    }
}
