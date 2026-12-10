package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import kotlinx.io.files.Path

// Os.mkdir rather than java.nio, for the reason FilePermissions.android.kt gives.
internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    Os.mkdir(path.toString(), mode)
    FolderMade.Made
} catch (e: ErrnoException) {
    FolderMade.Refused(alreadyExists = e.errno == OsConstants.EEXIST, e.typed(path))
}
