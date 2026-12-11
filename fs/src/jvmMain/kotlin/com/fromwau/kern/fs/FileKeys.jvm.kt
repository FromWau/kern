package com.fromwau.kern.fs

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path as JavaPath

internal actual fun keyAt(path: JavaPath): PathKey {
    if (!hasUnixView) return PathKey.Untold
    return try {
        PathKey.Found(Files.readAttributes(path, "unix:dev,ino").fileKey())
    } catch (_: NoSuchFileException) {
        PathKey.Missing
    }
}

/** The [FileKey] in attributes the JDK's `unix` view read, `dev` and `ino` among them. */
internal fun Map<String, Any?>.fileKey(): FileKey = FileKey(device = get("dev") as Long, inode = get("ino") as Long)
