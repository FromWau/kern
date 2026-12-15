@file:OptIn(ExperimentalWasmInterop::class, UnsafeWasmMemoryApi::class)

package com.fromwau.kern.terminal

import com.fromwau.kern.result.errorOrNull
import kotlin.wasm.ExperimentalWasmInterop
import kotlin.wasm.WasmImport
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator

/**
 * Writes 256 KiB in 4 KiB writes to standard output, or to standard error when given any argument, and reports on the
 * other stream: `full` once the first 64 KiB, what a Linux pipe holds, went through, then `written`, or the first
 * write that failed.
 */
public fun main() {
    val terminal = defaultTerminal()
    val stream = if (argumentCount() > 1) Stream.Err else Stream.Out
    val write: (String) -> Unit = if (stream == Stream.Err) terminal::err else terminal::out
    val report: (String) -> Unit = if (stream == Stream.Err) terminal::out else terminal::err
    val chunk = "y".repeat(CHUNK - 1) + "\n"
    repeat(CHUNKS) { index ->
        write(chunk)
        val failure = terminal.writeResult(stream).errorOrNull()
        if (failure != null) {
            report("$failure\n")
            return
        }
        if ((index + 1) * CHUNK == PIPE_CAPACITY) report("full\n")
    }
    report("written\n")
}

// Both hosts count the module's own path as the first argument.
private fun argumentCount(): Int = withScopedMemoryAllocator { allocator ->
    val sizes = allocator.allocate(8)
    if (argsSizesGet(sizes.address.toInt(), (sizes + 4).address.toInt()) != 0) 0 else sizes.loadInt()
}

@WasmImport("wasi_snapshot_preview1", "args_sizes_get")
private external fun argsSizesGet(count: Int, bufferSize: Int): Int

private const val CHUNK = 4096
private const val CHUNKS = 64
private const val PIPE_CAPACITY = 64 * 1024
