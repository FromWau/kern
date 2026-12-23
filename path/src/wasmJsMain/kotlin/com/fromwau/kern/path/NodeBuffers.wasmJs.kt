@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

// A Kotlin/Wasm ByteArray lives outside JavaScript's memory, so its bytes cross as one string of chars 0 to 255, which
// Node reads and writes as latin1: two to four times faster than a JavaScript call per byte.
@InternalKernApi
public actual fun ByteArray.toNodeBuffer(
    from: Int,
    to: Int,
): NodeBuffer {
    val chars = CharArray(to - from) { (this[from + it].toInt() and 0xFF).toChar() }
    return latin1Buffer(chars.concatToString())
}

@InternalKernApi
public actual fun NodeBuffer.copyInto(
    bytes: ByteArray,
    at: Int,
    count: Int,
) {
    val text = latin1Text(this, count)
    for (i in 0 until count) bytes[at + i] = text[i].code.toByte()
}

private fun latin1Buffer(text: String): NodeBuffer = js("Buffer.from(text, 'latin1')")

private fun latin1Text(
    buffer: NodeBuffer,
    count: Int,
): String = js("buffer.toString('latin1', 0, count)")
