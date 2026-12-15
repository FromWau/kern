package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.PseudoFileSystem
import com.fromwau.kern.fs.canonicalPath
import com.fromwau.kern.fs.folderOrNull
import com.fromwau.kern.fs.readBytes
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.getOrNull

private val mountTable = Path("/proc/self/mountinfo")

// The mount table rather than Files.getFileStore, which Android refuses an app. Where there is no table, as on macOS
// and Windows, there is no procfs or sysfs either.
internal actual fun pseudoFileSystemOf(path: Path): PseudoFileSystem? {
    // A file Android's SELinux will not let the app look up, as /sys/kernel/uevent_seqnum, is judged by its folder.
    val real = generateSequence(path) { it.folderOrNull() }
        .firstNotNullOfOrNull { it.canonicalPath().getOrNull() }
        ?: return null
    val mountInfo = mountTable.readBytes(maxBytes = 16L * 1024 * 1024).getOrNull() ?: return null
    return when (mountedTypeAt(mountInfo, real)) {
        "proc" -> PseudoFileSystem.Proc
        "sysfs" -> PseudoFileSystem.Sys
        else -> null
    }
}
