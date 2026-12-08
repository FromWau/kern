package com.fromwau.kern.exec

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE

actual fun <T> withEnviron(
    change: (List<ByteArray>) -> List<ByteArray>,
    block: (List<ByteArray>) -> T,
): T = Arena.ofShared().use { arena ->
    val entries = change(inheritedEnvironment())
    val array = arena.allocate(ADDRESS, entries.size + 1L)
    entries.forEachIndexed { index, entry ->
        val text = arena.allocate(entry.size + 1L)
        MemorySegment.copy(entry, 0, text, JAVA_BYTE, 0, entry.size)
        array.setAtIndex(ADDRESS, index.toLong(), text)
    }
    array.setAtIndex(ADDRESS, entries.size.toLong(), MemorySegment.NULL)
    val previous = Libc.environ.get(ADDRESS, 0)
    Libc.environ.set(ADDRESS, 0, array)
    try {
        block(entries)
    } finally {
        Libc.environ.set(ADDRESS, 0, previous)
    }
}
