package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import java.nio.file.Files

internal actual fun fileIdentity(path: Path): FileIdentity? {
    // Without the unix view (Windows) java.nio reads no link count and no uid, so both are unknown.
    if (!hasUnixView) return null
    val uid = effectiveUserId ?: return null
    return try {
        val file = path.toNio()
        FileIdentity(
            linkCount = (Files.getAttribute(file, "unix:nlink") as Int).toLong(),
            ownedByCurrentUser = (Files.getAttribute(file, "unix:uid") as Int).toUInt().toLong() == uid,
            carriesAttributes = FfmFiles.here?.attributesOf(path)?.carriesAttributes() ?: true,
        )
    } catch (_: Exception) {
        null
    }
}

// java.nio's UserDefinedFileAttributeView reaches only `user.*`, which would drop a POSIX ACL and any other namespace.
internal actual fun copyAttributes(
    from: Path,
    to: Path,
): Boolean {
    val calls = FfmFiles.here ?: return false
    return copyAttributes(calls.attributesOf(from), calls.attributesOf(to))
}
