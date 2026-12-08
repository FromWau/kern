package com.fromwau.kern.socket

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalForeignApi::class)
class SocketAddressLinuxTest {
    @Test
    fun `an address is as long as the family the path and its NUL`() = memScoped {
        assertEquals(2 + 2 + 1, socketAddress("ab")?.length?.toInt())
        assertEquals(2 + "é".encodeToByteArray().size + 1, socketAddress("é")?.length?.toInt())
    }
}
