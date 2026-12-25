package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

public actual fun fileKeyOrNull(path: Path): FileKey? = fileKeyOrNull(path, followLinks = true)

internal actual fun fileKeyAt(path: Path): FileKey? = try {
    (keyAt(path) as? PathKey.Found)?.key
} catch (_: UnsupportedOperationException) {
    // Windows has no `unix` view of a file, which the key is read from.
    null
}

/** [fileKeyOrNull], a link at [path] followed only with [followLinks]. */
internal fun fileKeyOrNull(
    path: Path,
    followLinks: Boolean,
): FileKey? = try {
    (keyAt(path, followLinks) as? PathKey.Found)?.key
} catch (_: Exception) {
    null
}

// Thread.sleep clears the interrupt as it throws, so it is set again for whoever asked this thread to stop.
internal actual fun sleepMillis(millis: Long): Boolean = try {
    Thread.sleep(millis)
    true
} catch (_: InterruptedException) {
    Thread.currentThread().interrupt()
    false
}

internal actual fun printToStandardError(text: String) {
    System.err.println(text)
}
