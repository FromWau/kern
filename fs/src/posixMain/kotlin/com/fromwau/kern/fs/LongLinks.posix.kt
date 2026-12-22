@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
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
import platform.posix.close
import platform.posix.errno
import platform.posix.set_posix_errno

/** How long a path a hop on the way may be: far below Apple's 1024 bytes. */
internal const val HOP_BYTES = 512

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

/**
 * Follows the links on the way to [path], read from the folder open as [from], itself, and the one at its last name
 * where [followLast], then answers [call] for what it reached: a name of a few hundred bytes with no link on it, in a
 * folder held open meanwhile. No string it hands the system grows with the way, so only the names themselves are held
 * to a length. Answers -1 with errno set where the way cannot be followed. It holds two descriptors at most, and none
 * for a way shorter than [HOP_BYTES].
 */
internal fun reachByFolders(
    path: Path,
    followLast: Boolean,
    from: Int = WORKING_DIRECTORY,
    call: (folder: Int, name: OsString) -> Int,
): Int {
    var folder = from
    // The way from folder so far, every link on it already followed.
    var way = if (path.isAbsolute) path.root() else Path("")
    val pending = ArrayDeque(path.steps() + folderOnlyEnd(path.toOsString()))
    var followed = 0
    fun moveTo(next: Int) {
        if (folder != from && folder != WORKING_DIRECTORY) close(folder)
        folder = next
    }
    try {
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            val next = way.entry(name)
            if (pending.isEmpty() && !followLast) return call(folder, next.toOsString())
            val target = when (val read = if (name.isDotName()) TargetRead.NoLink else readTargetAt(folder, next)) {
                is TargetRead.Target -> read.target
                TargetRead.Failed -> return -1
                TargetRead.NoLink -> {
                    way = next
                    if (pending.isNotEmpty() && way.encodedBytes().size > HOP_BYTES) {
                        val opened = openAt(folder, way.toOsString(), TRAVERSAL_OPEN, 0)
                        if (opened < 0) return -1
                        moveTo(opened)
                        way = Path("")
                    }
                    continue
                }
            }
            if (++followed > LINKS_FOLLOWED) {
                set_posix_errno(ELOOP)
                return -1
            }
            val targetPath = Path(target)
            if (targetPath.isAbsolute) {
                moveTo(WORKING_DIRECTORY)
                way = targetPath.root()
            }
            pending.addAll(0, targetPath.steps() + folderOnlyEnd(target))
        }
        return call(folder, if (way.encodedBytes().isEmpty()) CURRENT_DIR else way.toOsString())
    } finally {
        val answered = errno
        moveTo(WORKING_DIRECTORY)
        set_posix_errno(answered)
    }
}

/** What reading a name as a symlink came to. */
private sealed interface TargetRead {
    class Target(val target: OsString) : TargetRead

    data object NoLink : TargetRead

    /** It could not be read, errno saying why. */
    data object Failed : TargetRead
}

private fun readTargetAt(
    folder: Int,
    name: Path,
): TargetRead = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    val length = readLinkAt(folder, name.toOsString(), buffer, PATH_MAX)
    when {
        length == 0 -> {
            // As Apple's kernel answers for a link that holds nothing; Linux makes none.
            set_posix_errno(ENOENT)
            TargetRead.Failed
        }
        length in 1..<PATH_MAX -> TargetRead.Target(OsString.fromSystemBytes(buffer.readBytes(length)))
        length < 0 && errno == EINVAL -> TargetRead.NoLink
        else -> {
            // A target that fills the buffer may have been cut short.
            if (length >= 0) set_posix_errno(ENAMETOOLONG)
            TargetRead.Failed
        }
    }
}
