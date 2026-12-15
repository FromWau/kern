package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}
