package com.fromwau.kern.fs

import android.system.StructStat
import com.fromwau.kern.path.Path

internal fun StructStat.fileKey(): FileKey = FileKey(device = st_dev, inode = st_ino)

public actual fun fileKeyOrNull(path: Path): FileKey? = fileKeyOrNull(path, followLinks = true)

internal actual fun fileKeyAt(path: Path): FileKey? = (keyAt(path) as? PathKey.Found)?.key

/** [fileKeyOrNull], a link at [path] followed only with [followLinks]. */
internal fun fileKeyOrNull(
    path: Path,
    followLinks: Boolean,
): FileKey? = try {
    (keyAt(path, followLinks) as? PathKey.Found)?.key
} catch (_: Exception) {
    null
}
