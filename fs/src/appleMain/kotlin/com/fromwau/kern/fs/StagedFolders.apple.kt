package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import platform.posix.RENAME_EXCL
import platform.posix.errno
import platform.posix.renameatx_np

internal actual fun renameExclusiveAt(
    folder: Int,
    from: String,
    to: String,
): Int = if (renameatx_np(folder, from, folder, to, RENAME_EXCL.toUInt()) == 0) 0 else errno

// renameatx_np answers ENOTSUP for a flag the file system does not take, which is already Unsupported.
internal actual val renameFlagRefusal: Errno? = null
