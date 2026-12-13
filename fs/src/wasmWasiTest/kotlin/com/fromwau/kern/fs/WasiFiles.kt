@file:OptIn(UnsafeWasmMemoryApi::class)

package com.fromwau.kern.fs

import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.withScopedMemoryAllocator
import kotlinx.io.files.Path

internal actual fun Path.symlinkHolding(target: String): Path = also { link ->
    val at = link.wasiPath()
    withScopedMemoryAllocator { allocator ->
        val text = allocator.utf8(target)
        val name = allocator.utf8(at.relative)
        wasiCall(link) { pathSymlink(text.address, text.length, at.fd, name.address, name.length) }
    }
}
