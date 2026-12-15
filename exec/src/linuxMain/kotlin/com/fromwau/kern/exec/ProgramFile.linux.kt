@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.exec

import com.fromwau.kern.exec.spawn.kern_exec_may_execute
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import platform.posix.S_IFMT
import platform.posix.S_IFREG
import platform.posix.errno
import platform.posix.stat

internal actual fun programFile(path: Path): ProgramFile = memScoped {
    val status = alloc<stat>()
    val name = cPath(path)
    programFileOf(
        errno = if (stat(name, status.ptr) == 0) 0 else errno,
        isRegularFile = { status.st_mode.toInt() and S_IFMT == S_IFREG },
        mayExecute = { kern_exec_may_execute(name) == 0 },
    )
}
