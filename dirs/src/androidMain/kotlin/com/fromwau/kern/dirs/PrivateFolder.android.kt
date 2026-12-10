package com.fromwau.kern.dirs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.io.files.Path

internal actual fun folderStatusOrNull(path: Path): FolderStatus? = try {
    val info = Os.stat(path.toString())
    FolderStatus(OsConstants.S_ISDIR(info.st_mode), ownerId = info.st_uid.toUInt().toLong(), mode = info.st_mode)
} catch (_: ErrnoException) {
    null
}
