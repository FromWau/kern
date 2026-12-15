package com.fromwau.kern.socket

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes

/** Where `sun_path` starts in a `sockaddr_un`, after its `sa_family_t`. */
internal const val SUN_PATH_OFFSET: Int = 2

/** The room `sun_path` has in a `sockaddr_un`, the same on every Linux architecture. */
internal const val SUN_PATH_BYTES: Int = 108

/** [path] as `sun_path` bytes ending in their NUL, or null where they do not fit in a `sockaddr_un`. */
internal fun socketPathBytes(path: Path): ByteArray? {
    val bytes = path.encodedBytes()
    return if (bytes.size >= SUN_PATH_BYTES) null else bytes + 0
}
