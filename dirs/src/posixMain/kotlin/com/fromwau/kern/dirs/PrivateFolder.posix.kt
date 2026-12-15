package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.stat

@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal actual fun folderStatusOrNull(path: Path): FolderStatus? = memScoped {
    val info = alloc<stat>()
    if (stat(cPath(path), info.ptr) != 0) return@memScoped null
    val mode = info.st_mode.toInt()
    FolderStatus(isDirectory = (mode and S_IFMT) == S_IFDIR, ownerId = info.st_uid.toLong(), mode = mode)
}
