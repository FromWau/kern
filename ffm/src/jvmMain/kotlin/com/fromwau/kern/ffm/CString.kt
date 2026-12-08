package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi
import com.fromwau.kern.text.encodeUtf8
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment

/** [text] as a NUL-terminated UTF-8 C string in [arena], each unpaired surrogate as U+FFFD, as native passes it. */
@InternalKernApi
public fun cString(
    arena: Arena,
    text: String,
): MemorySegment {
    val bytes = text.encodeUtf8()
    // Zeroed, so the byte after the copy ends the string.
    return arena.allocate(bytes.size + 1L).copyFrom(MemorySegment.ofArray(bytes))
}
