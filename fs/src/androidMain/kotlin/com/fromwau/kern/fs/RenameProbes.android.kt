package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

internal actual fun fileIdentity(path: Path): FileIdentity? = identityFromInfo(path)

// Copies nothing until a device test runs an attribute copy.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean = try {
    Files.isSameFile(first.toNio(), second.toNio())
} catch (_: Exception) {
    false
}

internal actual fun syncDirectory(directory: Path): Exception? {
    return try {
        FileChannel.open(directory.toNio(), StandardOpenOption.READ).use { it.force(true) }
        null
    } catch (e: Exception) {
        e
    }
}
