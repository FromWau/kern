package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry

/** How long a path a hop on the way may be: far below Apple's 1024 bytes. */
internal const val HOP_BYTES = 512

/**
 * The calls [reachByFolders] makes on folders open as descriptors. One that fails answers a number below 0, which is
 * handed on as it is, so where the reason is kept beside it, as in errno, nothing after it may change that.
 */
internal interface HopCalls {
    /** What stands for the working directory in place of an open folder. */
    val workingDirectory: Int

    /** Opens the folder at [way], read from [folder], to look up names in; a link at its last name is refused. */
    fun openFolder(
        folder: Int,
        way: OsString,
    ): Int

    fun readTarget(
        folder: Int,
        name: OsString,
    ): TargetRead

    /** Closes [folder], a failure kept as it was. */
    fun close(folder: Int)

    /** The failure of a way that follows too many links. */
    fun looped(): Int
}

/** What reading a name as a symlink came to. */
internal sealed interface TargetRead {
    class Target(val target: OsString) : TargetRead

    data object NoLink : TargetRead

    /** It could not be read, for what [answer] says. */
    class Failed(val answer: Int) : TargetRead
}

/**
 * Follows the links on the way to [path], read from the folder open as [from], itself, and the one at its last name
 * where [followLast], then answers [call] for what it reached: a name of a few hundred bytes with no link on it, in a
 * folder held open meanwhile. No string it hands the system grows with the way, so only the names themselves are held
 * to a length. Answers what failed where the way cannot be followed. It holds two descriptors at most, and none for a
 * way shorter than [HOP_BYTES].
 */
internal fun HopCalls.reachByFolders(
    path: Path,
    followLast: Boolean,
    from: Int = workingDirectory,
    call: (folder: Int, name: OsString) -> Int,
): Int {
    var folder = from
    // The way from folder so far, every link on it already followed.
    var way = if (path.isAbsolute) path.root() else Path("")
    val pending = ArrayDeque(path.steps() + folderOnlyEnd(path.toOsString()))
    var followed = 0
    fun moveTo(next: Int) {
        if (folder != from && folder != workingDirectory) close(folder)
        folder = next
    }
    try {
        while (pending.isNotEmpty()) {
            val name = pending.removeFirst()
            val next = way.entry(name)
            if (pending.isEmpty() && !followLast) return call(folder, next.toOsString())
            val read = if (name.isDotName()) TargetRead.NoLink else readTarget(folder, next.toOsString())
            val target = when (read) {
                is TargetRead.Target -> read.target
                is TargetRead.Failed -> return read.answer
                TargetRead.NoLink -> {
                    way = next
                    if (pending.isNotEmpty() && way.encodedBytes().size > HOP_BYTES) {
                        val opened = openFolder(folder, way.toOsString())
                        if (opened < 0) return opened
                        moveTo(opened)
                        way = Path("")
                    }
                    continue
                }
            }
            if (++followed > LINKS_FOLLOWED) return looped()
            val targetPath = Path(target)
            if (targetPath.isAbsolute) {
                moveTo(workingDirectory)
                way = targetPath.root()
            }
            pending.addAll(0, targetPath.steps() + folderOnlyEnd(target))
        }
        return call(folder, if (way.encodedBytes().isEmpty()) CURRENT_DIR else way.toOsString())
    } finally {
        moveTo(workingDirectory)
    }
}
