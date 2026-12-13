@file:OptIn(UnsafeWasmMemoryApi::class, InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlinx.io.files.Path

// Preview1 has no owner, group or attribute call, so there is nothing to copy, as on Windows.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean = true

internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean = true

// Preview1 has no owner a rename could lose, so every file counts as this user's.
internal actual fun fileIdentity(path: Path): FileIdentity? = try {
    FileIdentity(linkCount = statAt(path, follow = true).nlink, ownedByCurrentUser = true)
} catch (_: OsCallFailure) {
    null
}

@InternalKernApi
public actual fun fileKeyOrNull(path: Path): FileKey? = try {
    statAt(path, follow = true).fileKey()
} catch (_: OsCallFailure) {
    null
}

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}

internal actual fun syncDirectory(directory: Path): Exception? {
    val fd = try {
        openAt(directory, OpenFlag.DIRECTORY.bit, Right.FOLDER, fdflags = 0, follow = true)
    } catch (e: OsCallFailure) {
        return e
    }
    val failure = try {
        wasiCall(directory) { fdSync(fd) }
        null
    } catch (e: OsCallFailure) {
        e
    }
    closeQuietly(fd)
    return failure
}

internal actual fun renameOver(
    from: Path,
    to: Path,
): Unit = fileCalls.move(from, to)
