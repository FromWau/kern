package com.fromwau.kern.dirs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.fromwau.kern.host.effectiveUserId
import kotlinx.io.files.Path

internal actual fun isPrivateFolder(path: Path): Boolean = try {
    val info = Os.stat(path.toString())
    OsConstants.S_ISDIR(info.st_mode) &&
        info.st_uid.toUInt().toLong() == effectiveUserId &&
        (info.st_mode and PERMISSION_BITS) == PRIVATE_MODE
} catch (_: ErrnoException) {
    false
}
