package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

// A ByteArray is an Int8Array on Kotlin/JS, so Node reads the array's own memory.
@InternalKernApi
public actual fun ByteArray.toNodeBuffer(
    from: Int,
    to: Int,
): NodeBuffer = bufferView(this, from, to - from)

@InternalKernApi
public actual fun NodeBuffer.copyInto(
    bytes: ByteArray,
    at: Int,
    count: Int,
): Unit = copyBuffer(this, bytes, at, count)

private fun bufferView(
    bytes: ByteArray,
    from: Int,
    count: Int,
): NodeBuffer = js("Buffer.from(bytes.buffer, bytes.byteOffset + from, count)")

private fun copyBuffer(
    buffer: NodeBuffer,
    bytes: ByteArray,
    at: Int,
    count: Int,
): Unit = js("bytes.set(new Int8Array(buffer.buffer, buffer.byteOffset, count), at)")
