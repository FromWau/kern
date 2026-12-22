package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.text.InternalKernApi
import java.io.Closeable
import java.nio.file.FileSystemException
import java.nio.file.Paths
import kotlin.time.Instant

/** Where Linux lists the descriptors this process has open, each a link to what it holds. */
internal const val PROC_DESCRIPTORS = "/proc/self/fd"

/** How often a file replaced while it is opened is opened again before giving up. */
private const val REACH_ATTEMPTS = 4

/**
 * Holds the file at [at] open as itself, a link there followed only with [followLinks], needing no permission on it.
 * Closing it drops no lock and tells no watcher. Null when nothing is there, or throws why it could not be opened.
 */
internal expect fun holdFile(
    at: Path,
    followLinks: Boolean,
): HeldDescriptor?

/**
 * The mode, time and info of a file a channel has open, which java.nio gives a channel no call for. They go through
 * [held], so they stay that file's whatever its name leads to by now; without `/proc` there is none, and they go by
 * [path], the file's name.
 */
internal class FileReach(
    var path: Path,
    private val held: HeldDescriptor?,
) : AutoCloseable {
    /** Runs [call] with the path that reaches the file, its failure naming [path]. */
    inline fun <T> named(call: (at: Path) -> T): T {
        val link = held?.link ?: return call(path)
        return try {
            call(link)
        } catch (e: Exception) {
            throw e.renamed(from = link, to = path)
        }
    }

    @OptIn(InternalKernApi::class)
    fun setModifiedTime(time: Instant) = named { writeLastModified(it, time) }

    fun permissionBits(): Int? = named { permissionBits(it) }

    @OptIn(InternalKernApi::class)
    fun setPermissions(bits: Int) = named { setFilePermissions(it, bits) }

    fun info(): FileInfo = named { fileInfoAt(it) }

    override fun close() {
        held?.close()
    }
}

/** An open [channel] and the [reach] of the file it has open. */
internal data class Reached<T>(val channel: T, val reach: FileReach)

/**
 * What [open] opens at [path] with the reach of that very file, given [permissions] when there are any, since the umask
 * can narrow a new file's mode and one already there has its own. A file replaced meanwhile is opened again. Throws why
 * the file could not be opened or its mode not be set, nothing left open.
 */
internal fun <T : Closeable> openReached(
    path: Path,
    followLinks: Boolean,
    permissions: Int?,
    open: () -> T,
): Reached<T> {
    repeat(REACH_ATTEMPTS) {
        val channel = open()
        try {
            val reach = reachOf(path, followLinks)
            if (reach != null) {
                try {
                    if (permissions != null) reach.setPermissions(permissions)
                } catch (e: Exception) {
                    reach.close()
                    throw e
                }
                return Reached(channel, reach)
            }
        } catch (e: Exception) {
            channel.close()
            throw e
        }
        channel.close()
    }
    throw FileSystemException(path.toNio().toString(), null, "replaced while it was being opened")
}

/** The reach of the file at [path] when this process has it open already, or null when it is another by now. */
private fun reachOf(
    path: Path,
    followLinks: Boolean,
): FileReach? {
    if (!procFoldersHere) return FileReach(path, held = null)
    val held = holdFile(path, followLinks) ?: return null
    val open = try {
        held.isOpenTwice()
    } catch (e: Exception) {
        held.close()
        throw e
    }
    if (open) return FileReach(path, held)
    held.close()
    return null
}

/** Whether another descriptor of this process holds the same file, as the channel does that was opened before it. */
private fun HeldDescriptor.isOpenTwice(): Boolean {
    val key = fileKeyOrNull(link, followLinks = true) ?: return false
    // The system hands out the lowest free number, so the channel's is most often the next one down.
    for (other in number - 1 downTo 0) {
        if (keyOrNull(Paths.get("$PROC_DESCRIPTORS/$other")) == key) return true
    }
    return findDescriptor(key, Paths.get(PROC_DESCRIPTORS), besides = number) != null
}

/**
 * Gives the file at [at] the mode [permissions] when it is the one this channel, just opened there, has open; false
 * when it is another by now. Throws why the mode could not be set, this closed.
 */
internal fun Closeable.givenPermissions(
    at: Path,
    followLinks: Boolean,
    permissions: Int,
): Boolean = try {
    reachOf(at, followLinks)?.use { it.setPermissions(permissions) } != null
} catch (e: Exception) {
    close()
    throw e
}
