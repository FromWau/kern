package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class ErrnoWasmWasiTest {
    @Test
    fun `a WASI host numbers each errno as the WASI preview1 enum does`() =
        assertEquals(Errno.entries.map { it.wasi }, Errno.entries.map { it.valueHere() })
}
