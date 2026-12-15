@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.path.OsString
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

// WASI has no lookup by name: the host hands over the whole list or nothing.
internal actual fun variableHere(name: String): OsString? = variablesHere()[OsString(name)]

internal actual fun variablesHere(): Map<OsString, OsString> = withScopedMemoryAllocator { allocator ->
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
    val variables = LinkedHashMap<OsString, OsString>()
    entriesOf(ByteArray(bufferSize) { (buffer + it).loadByte() }).forEach(variables::putEntry)
    variables
}

private const val SUCCESS = 0

@WasmImport("wasi_snapshot_preview1", "environ_sizes_get")
private external fun environSizesGet(count: Int, bufferSize: Int): Int

@WasmImport("wasi_snapshot_preview1", "environ_get")
private external fun environGet(pointers: Int, buffer: Int): Int
