package com.fromwau.kern.dirs

import com.fromwau.kern.host.effectiveUserId
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.io.files.Path
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.stat

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal actual fun isPrivateFolder(path: Path): Boolean = memScoped {
    val info = alloc<stat>()
    if (stat(path.toString(), info.ptr) != 0) return@memScoped false
    val mode = info.st_mode.toInt()
    // The effective user, not the real one: access is checked against it, while the account home is the real user's.
    (mode and S_IFMT) == S_IFDIR &&
        info.st_uid.toLong() == effectiveUserId &&
        (mode and PERMISSION_BITS) == PRIVATE_MODE
}
