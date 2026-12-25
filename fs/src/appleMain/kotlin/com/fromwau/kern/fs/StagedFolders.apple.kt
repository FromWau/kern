package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.cName
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import platform.posix.RENAME_EXCL
import platform.posix.errno
import platform.posix.renameatx_np

@OptIn(ExperimentalForeignApi::class)
internal actual fun renameExclusiveAt(
    folder: Int,
    from: OsString,
    to: OsString,
): Int = memScoped {
    if (renameatx_np(folder, cName(from), folder, cName(to), RENAME_EXCL.toUInt()) == 0) 0 else errno
}
