@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.env

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

internal actual fun argumentsHere(): Result<List<OsString>, ArgumentsError> = withScopedMemoryAllocator { allocator ->
    val sizes = allocator.allocate(8)
    val sized = argsSizesGet(sizes.address.toInt(), (sizes + 4).address.toInt())
    if (sized != SUCCESS) return@withScopedMemoryAllocator Err(refusalOf(sized))
    val count = sizes.loadInt()
    val bufferSize = (sizes + 4).loadInt()
    if (count == 0) return@withScopedMemoryAllocator Ok(emptyList())
    val pointers = allocator.allocate(count * 4)
    val buffer = allocator.allocate(bufferSize)
    val read = argsGet(pointers.address.toInt(), buffer.address.toInt())
    if (read != SUCCESS) return@withScopedMemoryAllocator Err(refusalOf(read))
    Ok(argumentsOf(ByteArray(bufferSize) { (buffer + it).loadByte() }))
}

private const val SUCCESS = 0

private fun refusalOf(errno: Int): ArgumentsError = ArgumentsError.Refused(SystemCause.ofErrno(errno), errno)

@WasmImport("wasi_snapshot_preview1", "args_sizes_get")
private external fun argsSizesGet(count: Int, bufferSize: Int): Int

@WasmImport("wasi_snapshot_preview1", "args_get")
private external fun argsGet(pointers: Int, buffer: Int): Int
