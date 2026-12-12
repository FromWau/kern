package com.fromwau.kern.fs

/** A Node `Buffer` holding [this] array's bytes from [from] until [to], for Node to read from. */
internal expect fun ByteArray.toNodeBuffer(
    from: Int = 0,
    to: Int = size,
): NodeBuffer

/** Copies the first [count] bytes of [this] buffer into [bytes] at [at]. */
internal expect fun NodeBuffer.copyInto(
    bytes: ByteArray,
    at: Int = 0,
    count: Int = length,
)
