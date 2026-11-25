@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.env

import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

public actual object SystemVariables : Variables {
    // WASI has no lookup by name: the host hands over the whole list or nothing.
    actual override fun get(name: String): String? = if (isVariableName(name)) all()[name] else null

    actual override fun all(): Map<String, String> = withScopedMemoryAllocator { allocator ->
        val sizes = allocator.allocate(8)
        if (environSizesGet(sizes.address.toInt(), (sizes + 4).address.toInt()) != SUCCESS) {
            return@withScopedMemoryAllocator emptyMap()
        }
        val count = sizes.loadInt()
        val bufferSize = (sizes + 4).loadInt()
        if (count == 0) return@withScopedMemoryAllocator emptyMap()
        val pointers = allocator.allocate(count * 4)
        val buffer = allocator.allocate(bufferSize)
        if (environGet(pointers.address.toInt(), buffer.address.toInt()) != SUCCESS) {
            return@withScopedMemoryAllocator emptyMap()
        }
        // Each variable is a NAME=value entry ending in a NUL, packed one after another.
        val bytes = ByteArray(bufferSize) { (buffer + it).loadByte() }
        val variables = LinkedHashMap<String, String>()
        var start = 0
        for (end in bytes.indices) {
            if (bytes[end] != 0.toByte()) continue
            variables.putEntry(bytes.copyOfRange(start, end))
            start = end + 1
        }
        variables
    }
}

private const val SUCCESS = 0

@WasmImport("wasi_snapshot_preview1", "environ_sizes_get")
private external fun environSizesGet(count: Int, bufferSize: Int): Int

@WasmImport("wasi_snapshot_preview1", "environ_get")
private external fun environGet(pointers: Int, buffer: Int): Int
