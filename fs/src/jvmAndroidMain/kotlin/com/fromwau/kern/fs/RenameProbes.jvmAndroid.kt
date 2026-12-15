package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean = try {
    Files.isSameFile(first.toNio(), second.toNio())
} catch (_: Exception) {
    false
}

internal actual fun syncDirectory(directory: Path): Exception? {
    // Windows refuses to open a directory as a channel, and has no directory sync to offer anyway.
    if (!hasUnixView) return null
    return try {
        FileChannel.open(directory.toNio(), StandardOpenOption.READ).use { it.force(true) }
        null
    } catch (e: Exception) {
        e
    }
}

// fileCalls moves with java.nio's ATOMIC_MOVE, one rename over the target.
internal actual val renameReplacesAtomically: Boolean = true
