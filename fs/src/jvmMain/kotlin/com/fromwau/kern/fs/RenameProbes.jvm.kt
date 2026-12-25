package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual fun fileIdentity(path: Path): FileIdentity? =
    identityFromInfo(path) { FfmFiles.calls().attributesOf(it).carriesAttributes() }

// java.nio's UserDefinedFileAttributeView reaches only `user.*`, which would drop a POSIX ACL and any other namespace.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean {
    val calls = FfmFiles.calls()
    return copyAttributes(calls.attributesOf(from), calls.attributesOf(to))
}

internal actual fun isSameFile(
    first: Path,
    second: Path,
): Boolean {
    val key = fileKeyOrNull(first) ?: return false
    return key == fileKeyOrNull(second)
}

internal actual fun syncDirectory(directory: Path): Exception? = failureOf { syncFolder(directory) }
