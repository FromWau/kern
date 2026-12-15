package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.PseudoFileSystem
import com.fromwau.kern.fs.folderOrNull
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.linux.statfs

// The f_type magic numbers of linux/magic.h.
private const val PROC_SUPER_MAGIC = 0x9fa0L
private const val SYSFS_MAGIC = 0x62656572L

@OptIn(ExperimentalForeignApi::class)
internal actual fun pseudoFileSystemOf(path: Path): PseudoFileSystem? = memScoped {
    val info = alloc<statfs>()
    val levels = generateSequence(path) { it.folderOrNull() }
    if (levels.none { statfs(cPath(it), info.ptr) == 0 }) return null
    when (info.f_type) {
        PROC_SUPER_MAGIC -> PseudoFileSystem.Proc
        SYSFS_MAGIC -> PseudoFileSystem.Sys
        else -> null
    }
}
