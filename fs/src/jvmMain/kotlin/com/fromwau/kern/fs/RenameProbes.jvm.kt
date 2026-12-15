package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import java.nio.file.Files

internal actual fun fileIdentity(path: Path): FileIdentity? {
    val uid = effectiveUserId ?: return null
    return try {
        val file = path.toNio()
        FileIdentity(
            linkCount = (Files.getAttribute(file, "unix:nlink") as Int).toLong(),
            ownedByCurrentUser = (Files.getAttribute(file, "unix:uid") as Int).toUInt().toLong() == uid,
            carriesAttributes = FfmFiles.calls().attributesOf(path).carriesAttributes(),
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
    val calls = FfmFiles.calls()
    return copyAttributes(calls.attributesOf(from), calls.attributesOf(to))
}
