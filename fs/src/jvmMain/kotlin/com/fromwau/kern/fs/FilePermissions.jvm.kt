package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path
import java.nio.file.Files

// The unix view's mode, unlike the posix view's permissions, holds the setuid, setgid and sticky bits too. The JVM runs
// fs on Linux alone, where that view is always there.
internal actual fun permissionBits(path: Path): Int? =
    Files.getAttribute(path.toNio(), UNIX_MODE) as Int and PERMISSION_BITS

// Files.isExecutable asks access(2) where there are posix permissions. Windows has no execute bit, so there any file
// may run as far as kern can say, and its extension decides.
internal actual fun mayExecuteAt(path: Path): Boolean =
    !hasPosixView || Files.isExecutable(path.toNio())

@InternalKernApi
public actual fun setFilePermissions(
    path: Path,
    bits: Int,
) {
    Files.setAttribute(path.toNio(), UNIX_MODE, bits)
}

private const val UNIX_MODE = "unix:mode"

// Without the unix view, as on Windows, a file has no group id to keep.
internal actual fun copyGroup(
    from: Path,
    to: Path,
): Boolean {
    if (!hasUnixView) return true
    return try {
        val group = Files.getAttribute(from.toNio(), "unix:gid")
        val copy = to.toNio()
        if (Files.getAttribute(copy, "unix:gid") != group) Files.setAttribute(copy, "unix:gid", group)
        true
    } catch (_: Exception) {
        false
    }
}
