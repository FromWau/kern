package com.fromwau.kern.exec

import com.fromwau.kern.ffm.AT_FDCWD
import com.fromwau.kern.ffm.CapturedErrno
import com.fromwau.kern.ffm.cString
import java.lang.foreign.Arena
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

// <fcntl.h> and <unistd.h> on Linux.
private const val AT_EACCESS = 0x200
private const val F_OK = 0
private const val X_OK = 1

internal actual fun programFile(path: Path): ProgramFile = Arena.ofConfined().use { arena ->
    val state = CapturedErrno.allocate(arena)
    val name = cString(arena, path.toString())
    fun access(mode: Int): Int = Libc.faccessat.invokeWithArguments(state, AT_FDCWD, name, mode, AT_EACCESS) as Int
    programFileOf(
        errno = if (access(F_OK) == 0) 0 else CapturedErrno.of(state),
        isRegularFile = { SystemFileSystem.metadataOrNull(path)?.isRegularFile == true },
        mayExecute = { access(X_OK) == 0 },
    )
}
