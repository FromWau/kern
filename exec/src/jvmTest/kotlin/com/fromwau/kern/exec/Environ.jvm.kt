package com.fromwau.kern.exec

import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout.ADDRESS

actual fun <T> withEnviron(
    change: (List<ByteArray>) -> List<ByteArray>,
    block: (List<ByteArray>) -> T,
): T = Arena.ofShared().use { arena ->
    val entries = change(inheritedEnvironment())
    val previous = Libc.environ.get(ADDRESS, 0)
    Libc.environ.set(ADDRESS, 0, cStrings(arena, entries))
    try {
        block(entries)
    } finally {
        Libc.environ.set(ADDRESS, 0, previous)
    }
}
