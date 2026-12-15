@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.path

import com.fromwau.kern.text.InternalKernApi

/** A Node `Buffer`, bytes in JavaScript's memory that Node's calls read and write. */
@InternalKernApi
public external interface NodeBuffer : JsAny {
    public val length: Int
}

/** A Node `Buffer` holding a copy of this path's units, so Node can never change the path. */
@InternalKernApi
public fun Path.toNodeBuffer(): NodeBuffer = units.copyOf().toNodeBuffer()

/** The name these bytes spell, copied out of the Buffer as they are. */
@InternalKernApi
public fun NodeBuffer.toOsString(): OsString = OsString.fromSystemBytes(toByteArray())

/** The path these bytes spell, copied out of the Buffer as they are. */
@InternalKernApi
public fun NodeBuffer.toKernPath(): Path = Path(toOsString())

/** A copy of this Buffer's bytes. */
@InternalKernApi
public fun NodeBuffer.toByteArray(): ByteArray = ByteArray(length).also { copyInto(it) }

/** A Node `Buffer` holding [this] array's bytes from [from] until [to], for Node to read from. */
@InternalKernApi
public expect fun ByteArray.toNodeBuffer(
    from: Int = 0,
    to: Int = size,
): NodeBuffer

/** Copies the first [count] bytes of [this] buffer into [bytes] at [at]. */
@InternalKernApi
public expect fun NodeBuffer.copyInto(
    bytes: ByteArray,
    at: Int = 0,
    count: Int = length,
)
