package com.fromwau.kern.fs

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.nio.file.Path as JavaPath
import kotlinx.io.files.Path

internal actual fun keyAt(path: JavaPath): PathKey = try {
    PathKey.Found(Os.stat(path.toString()).fileKey())
} catch (e: ErrnoException) {
    if (e.errno != OsConstants.ENOENT) throw e.typed(Path(path.toString()))
    PathKey.Missing
}

internal fun StructStat.fileKey(): FileKey = FileKey(device = st_dev, inode = st_ino)
