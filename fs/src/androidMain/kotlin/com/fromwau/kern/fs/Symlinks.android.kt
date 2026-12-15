package com.fromwau.kern.fs

import android.system.Os
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path

// java.nio keeps the target's bytes but drops a trailing slash, which Os.readlink keeps in a decoded String.
internal actual fun readLinkTarget(path: Path): OsString {
    val target = nioCall(path, followLast = false) { readLinkTargetByNio(path) }
    val text = path.toStringOrNull() ?: return target
    return targetKeepingTrailingSlash(target, osCall(path) { Os.readlink(text) })
}

// Os.symlink takes only text, so a name without an exact text goes through java.nio, which drops a trailing slash.
internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    val pathText = path.toStringOrNull()
    val targetText = target.toStringOrNull()
    if (pathText == null || targetText == null) return createLinkByNio(path, target)
    return failureOrNull { osCall(path) { Os.symlink(targetText, pathText) } }
}
