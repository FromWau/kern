@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.EINVAL
import platform.posix.ELOOP
import platform.posix.ENAMETOOLONG
import platform.posix.ENOENT
import platform.posix.PATH_MAX
import platform.posix.errno
import platform.posix.set_posix_errno

/** While set, [reaching] takes every path as one the system refused for its length, so Linux runs [reachByFolders]. */
internal val testPathsRefused = AtomicBoolean(false)

/**
 * What [direct], one call on the whole of [path], answers, or what [held] does where the system refused a path shorter
 * than `PATH_MAX` as too long. Apple's kernel puts a link's target before the names still to come and holds the two
 * together to `PATH_MAX`, 1024 bytes; Linux holds each to it alone, so there [direct]'s answer stands. Both answer -1
 * with errno set for a failure, and [held] is [reachByFolders]'s call. A relative [path] is read from the folder open
 * as [from].
 */
internal inline fun reaching(
    path: Path,
    followLast: Boolean,
    from: Int = WORKING_DIRECTORY,
    direct: () -> Int,
    noinline held: (folder: Int, name: OsString) -> Int,
): Int {
    if (!testPathsRefused.load()) {
        val answer = direct()
        if (answer != -1 || errno != ENAMETOOLONG || path.encodedBytes().size >= PATH_MAX) return answer
    }
    return reachByFolders(path, followLast, from, held)
}

/** [HopCalls.reachByFolders] with the system's own calls: -1 with errno set where it fails. */
internal fun reachByFolders(
    path: Path,
    followLast: Boolean,
    from: Int = WORKING_DIRECTORY,
    call: (folder: Int, name: OsString) -> Int,
): Int = PosixHops.reachByFolders(path, followLast, from, call)

private object PosixHops : HopCalls {
    override val workingDirectory: Int = WORKING_DIRECTORY

    override fun openFolder(
        folder: Int,
        way: OsString,
    ): Int = openAt(folder, way, SEARCH_OPEN, 0)

    override fun readTarget(
        folder: Int,
        name: OsString,
    ): TargetRead = memScoped {
        val buffer = allocArray<ByteVar>(PATH_MAX)
        val length = readLinkAt(folder, name, buffer, PATH_MAX)
        when {
            // As Apple's kernel answers for a link that holds nothing; Linux makes none.
            length == 0 -> TargetRead.Failed(failed(ENOENT))
            length in 1..<PATH_MAX -> TargetRead.Target(OsString.fromSystemBytes(buffer.readBytes(length)))
            length < 0 -> if (errno == EINVAL) TargetRead.NoLink else TargetRead.Failed(-1)
            // A target that fills the buffer may have been cut short.
            else -> TargetRead.Failed(failed(ENAMETOOLONG))
        }
    }

    override fun close(folder: Int) {
        val answered = errno
        val _ = platform.posix.close(folder)
        set_posix_errno(answered)
    }

    override fun looped(): Int = failed(ELOOP)

    private fun failed(reason: Int): Int {
        set_posix_errno(reason)
        return -1
    }
}
