@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.env.SystemVariables
import com.fromwau.kern.result.getOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

class WasiPreopenDriverTest {
    @Test
    fun `the test driver pre-opens tmp at fd 3`() {
        val name = withScopedMemoryAllocator { allocator ->
            val prestat = allocator.allocate(8)
            assertEquals(0, fdPrestatGet(FIRST_PREOPEN, prestat.address.toInt()))
            assertEquals(0, prestat.loadByte().toInt())
            val length = (prestat + 4).loadInt()
            val buffer = allocator.allocate(length)
            assertEquals(0, fdPrestatDirName(FIRST_PREOPEN, buffer.address.toInt(), length))
            ByteArray(length) { (buffer + it).loadByte() }.decodeToString()
        }
        assertEquals("/tmp", name)
    }

    @Test
    fun `TMPDIR is the preopen`() {
        assertEquals("/tmp", SystemVariables["TMPDIR"].getOrNull())
    }

    private companion object {
        const val FIRST_PREOPEN = 3
    }
}
