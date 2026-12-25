@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.errno
import platform.posix.set_posix_errno

/**
 * [PosixCalls.reaching] for C calls that answer -1 with errno set: [direct] on the whole of [path], and [held] on what
 * [reachByFolders] makes of it.
 */
internal inline fun reaching(
    path: Path,
    followLast: Boolean,
    direct: () -> Int,
    noinline held: (folder: Int, name: OsString) -> Int,
): Int {
    if (!testPathsRefused.load()) {
        val answer = direct()
        if (answer != -1 || !refusedForItsLinks(errno, path)) return answer
    }
    val answer = PosixHops(NativeCalls).reachByFolders(path, followLast) { folder, name ->
        val answered = held(folder, name)
        if (answered == -1) -errno else answered
    }
    if (answer >= 0) return answer
    set_posix_errno(-answer)
    return -1
}
