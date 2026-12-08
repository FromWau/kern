package com.fromwau.kern.socket

import java.lang.foreign.Arena
import kotlin.test.Test
import kotlin.test.assertEquals

class SocketAddressJvmTest {
    @Test
    fun `an address is as long as the family the path and its NUL`() = Arena.ofConfined().use { arena ->
        assertEquals(2L + 2 + 1, LibC.address(arena, "ab")?.byteSize())
        assertEquals(2L + "é".encodeToByteArray().size + 1, LibC.address(arena, "é")?.byteSize())
    }
}
