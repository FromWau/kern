package com.fromwau.kern.fs

import com.fromwau.kern.ffm.LINUX_O_PATH
import com.fromwau.kern.ffm.OpenFlag
import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.text.InternalKernApi
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption
import kotlin.time.Instant

/** Where Linux lists the descriptors this process has open, each a link to what it holds. */
internal const val PROC_DESCRIPTORS = "/proc/self/fd"

/** What [holdFile] answers. */
internal sealed interface FileHold {
    data class Held(val descriptor: HeldDescriptor) : FileHold

    /** Why the system refused, as the [errno] it left and its own [words] for it; [made] when a new file was left. */
    data class Refused(val errno: Int, val words: String, val made: Boolean = false) : FileHold

    /** The name is not text, which Android's opens do not take. */
    data object NotText : FileHold
}

/** Opens what is at [at] with [flags], close-on-exec, a file they create getting [mode] as the umask narrows it. */
internal expect fun holdFile(
    at: Path,
    flags: Int,
    mode: Int = 0,
): FileHold

/** The number of the group of what [path] reaches, following symlinks; throws when it cannot be read. */
internal expect fun groupOf(path: Path): Int

/** The Linux access control list of what [path] reaches, following symlinks, or null for none. */
internal expect fun accessListOf(path: Path): AccessList?

/** Hands what [path] reaches, following symlinks, to [group], throwing why it could not. */
internal expect fun setGroupOf(
    path: Path,
    group: Int,
)

/**
 * The mode, time and info of a file a channel has open, which java.nio gives a channel no call for. They go through
 * [held], so they stay that file's whatever its name leads to by now; where nothing is held they go by [path], the
 * file's name.
 */
internal class FileReach(
    var path: Path,
    private val held: HeldDescriptor?,
) : AutoCloseable {
    /** The number of the descriptor that holds the file, or null where nothing is held. */
    val heldAs: Int? get() = held?.number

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

    fun group(): Int = named { groupOf(it) }

    fun accessList(): AccessList? = named { accessListOf(it) }

    fun setGroup(group: Int) = named { setGroupOf(it, group) }

    fun info(): FileInfo = named { fileInfoAt(it) }

    override fun close() {
        held?.close()
    }
}

/** What [openReached] opens a file for, and with which [options]. */
internal enum class OpenedFor(
    val options: Set<StandardOpenOption>,
    /** Whether anything that is there already is refused. */
    val mustBeNew: Boolean = false,
    /** Whether anything but a regular file is refused before it is opened, since the open of a FIFO waits. */
    val regularOnly: Boolean = true,
    /** Whether a file this made is removed when it cannot be opened: not one another process may be using by then. */
    val removedOnFailure: Boolean = true,
    /** Whether the caller needs [Reached.key]. */
    val keyed: Boolean = false,
) {
    Writing(setOf(StandardOpenOption.WRITE)),
    WritingAtEnd(setOf(StandardOpenOption.WRITE, StandardOpenOption.APPEND)),
    Creating(setOf(StandardOpenOption.READ, StandardOpenOption.WRITE), mustBeNew = true),
    Appending(
        setOf(StandardOpenOption.WRITE, StandardOpenOption.APPEND),
        removedOnFailure = false,
        keyed = true,
    ),
    Locking(
        setOf(StandardOpenOption.READ, StandardOpenOption.WRITE),
        regularOnly = false,
        removedOnFailure = false,
        keyed = true,
    ),
}

/** What a test puts into the steps of [openReached]. */
internal class OpenSteps(
    /** Runs once nothing was found at the path, before the file is made. */
    val onMissing: () -> Unit = {},
    /** Runs once the file is held and looked at, before anything more is opened. */
    val onHeld: () -> Unit = {},
    val isMine: (FileInfo) -> Boolean = { it.ownedByMe == true },
)

/**
 * An open [channel], the [reach] of the file it has open and that file's [key], null where nothing was there when it
 * was looked at. Where nothing is held, [key] is what [FileReach.path] named just before the open.
 */
internal data class Reached(
    val channel: FileChannel,
    val reach: FileReach,
    val key: FileKey?,
)

/**
 * Opens the file at [path], made when missing, and gives it [permissions] when there are any, since the umask can
 * narrow a new file's mode and one already there has its own. The file is held first and the channel opened through the
 * hold, so both are of one file whatever [path] names by then. A new file asks for [permissions], or else
 * [newMode]. Throws why it could not be opened or its mode not be set, nothing left open, or [ReplacedMeanwhile].
 */
internal fun openReached(
    path: Path,
    followLinks: Boolean,
    permissions: Int?,
    newMode: Int,
    use: OpenedFor,
    steps: OpenSteps = OpenSteps(),
): Reached {
    // Java types no ENAMETOOLONG, and every system refuses a path this long.
    if (path.encodedBytes().size >= PATH_MAX_BYTES) {
        throw OsCallFailure(SystemCause.NameTooLong, path, "File name too long", Errno.ENAMETOOLONG.valueHere())
    }
    val mode = permissions ?: newMode
    val hold = if (procFoldersHere) holdOrMake(path, followLinks, mode, use, steps.onMissing) else null
    if (hold == null) return openByPath(path, followLinks, permissions, newMode, use)
    val reach = FileReach(path, hold.descriptor)
    var key: FileKey? = null
    var channel: FileChannel? = null
    try {
        val status = reach.named { nioStatus(it.toNio(), followLinks = true) }
        key = status.key
        steps.onHeld()
        val type = status.info.type
        if (type == FileType.Symlink) throw linkRefusal(path)
        if (use.regularOnly && type != FileType.Regular) throw NotRegularFileFailure(type)
        if (hold.madeAt == null && !steps.isMine(status.info)) {
            askAsCreating(path, followLinks, mode, use, status.key)
        }
        channel = if (hold.madeAt == null) reach.open(use.options) else reach.openNew(use.options)
        if (permissions != null) reach.setPermissions(permissions)
        return Reached(channel, reach, key)
    } catch (e: Exception) {
        channel?.close()
        if (hold.madeAt != null && use.removedOnFailure) removeQuietly(hold.madeAt, key)
        reach.close()
        throw e
    }
}

private fun FileReach.open(options: Set<StandardOpenOption>): FileChannel =
    named { FileChannel.open(it.toNio(), options) }

/** [open] of a file just made, whose mode may keep its owner from opening it again. */
private fun FileReach.openNew(options: Set<StandardOpenOption>): FileChannel {
    try {
        return open(options)
    } catch (e: AccessDeniedException) {
        // Its owner alone gets more than was asked, and only until the channel is open.
        val bits = permissionBits() ?: throw e
        setPermissions(bits or OWNER_READ_WRITE)
        val opened = open(options)
        try {
            setPermissions(bits)
        } catch (e: Exception) {
            opened.close()
            throw e
        }
        return opened
    }
}

/** A file held as [descriptor], [madeAt] being where this made it, or null for one that was there. */
private class MadeOrFound(
    val descriptor: HeldDescriptor,
    val madeAt: Path?,
)

/** Holds the file at [path], or makes it; null where its name cannot be given to the system. */
private fun holdOrMake(
    path: Path,
    followLinks: Boolean,
    mode: Int,
    use: OpenedFor,
    onMissing: () -> Unit,
): MadeOrFound? {
    val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
    val finding = LINUX_O_PATH or noFollow
    // Open for reading alone, so closing it tells no watcher that the file was written.
    val making = OpenFlag.CREAT.bit or OpenFlag.NONBLOCK.bit or noFollow
    if (!use.mustBeNew) {
        when (val held = holdFile(path, finding)) {
            is FileHold.Held -> return MadeOrFound(held.descriptor, madeAt = null)
            is FileHold.Refused -> if (!held.errno.meansFolderMoved()) throw held.failure(path, followLinks)
            FileHold.NotText -> return null
        }
    }
    onMissing()
    when (val made = holdFile(path, making or OpenFlag.EXCL.bit, mode)) {
        is FileHold.Held -> return MadeOrFound(made.descriptor, madeAt = path)
        is FileHold.Refused -> {
            if (made.made && use.removedOnFailure) deleteQuietly(path)
            val taken = made.errno == Errno.EEXIST.valueHere() && !use.mustBeNew
            if (!taken) throw made.failure(path, followLinks)
        }
        FileHold.NotText -> return null
    }
    // Made by another program since it was looked at, with a mode that may not let this one read it.
    val found = holdFile(path, finding)
    if (found is FileHold.Held) return MadeOrFound(found.descriptor, madeAt = null)
    // A link that leads to nothing. The system makes its target, since it follows no link another user planted in a
    // folder everyone may write (`fs.protected_symlinks`).
    return when (val held = holdWaitingOutLeases(path, making, mode)) {
        is FileHold.Held -> MadeOrFound(held.descriptor, madeAt = null)
        is FileHold.Refused -> throw held.failure(path, followLinks)
        FileHold.NotText -> null
    }
}

/** Why a link at [path] itself is not opened, as an open of it says. */
private fun linkRefusal(path: Path): Exception {
    val flags = OpenFlag.WRONLY.bit or OpenFlag.NOFOLLOW.bit or OpenFlag.NONBLOCK.bit
    return when (val asked = holdFile(path, flags)) {
        is FileHold.Refused if asked.errno == Errno.ENOENT.valueHere() -> ReplacedMeanwhile(path)
        is FileHold.Refused -> asked.failure(path, followLinks = false)
        is FileHold.Held -> {
            asked.descriptor.close()
            ReplacedMeanwhile(path)
        }
        FileHold.NotText -> ReplacedMeanwhile(path)
    }
}

/**
 * Asks the system whether another user's file, the one [key] tells, may be written by an open that would also make it,
 * throwing why not. In a folder everyone may write, such as `/tmp`, Linux refuses that for a file planted there
 * (`fs.protected_regular`), and says so only of an open by the file's name. The answer is for the file that open
 * reached, so it is thrown away when that is another one.
 */
private fun askAsCreating(
    path: Path,
    followLinks: Boolean,
    mode: Int,
    use: OpenedFor,
    key: FileKey,
) {
    // For reading too where the channel is, since a FIFO without a reader refuses an open for writing alone.
    val access = if (StandardOpenOption.READ in use.options) OpenFlag.RDWR else OpenFlag.WRONLY
    val noFollow = if (followLinks) 0 else OpenFlag.NOFOLLOW.bit
    val flags = access.bit or OpenFlag.CREAT.bit or OpenFlag.NONBLOCK.bit or noFollow
    when (val asked = holdWaitingOutLeases(path, flags, mode)) {
        is FileHold.Held -> asked.descriptor.use {
            if (keyAt(it.link) != PathKey.Found(key)) throw ReplacedMeanwhile(path)
        }
        is FileHold.Refused -> throw asked.failure(path, followLinks)
        FileHold.NotText -> throw ReplacedMeanwhile(path)
    }
}

/** [holdFile] with [flags] that keep it from waiting on a FIFO, but waiting for the holder of a lease to let go. */
private fun holdWaitingOutLeases(
    path: Path,
    flags: Int,
    mode: Int,
): FileHold = waitingOutLeases(
    leased = { it is FileHold.Refused && it.errno == Errno.EAGAIN.valueHere() },
    open = { holdFile(path, flags, mode) },
)

/** This refusal as java.nio throws it for an open of [path]. */
private fun FileHold.Refused.failure(
    path: Path,
    followLinks: Boolean,
): IOException {
    val file = path.toNio().toString()
    return when (errno) {
        Errno.EACCES.valueHere() -> AccessDeniedException(file)
        Errno.ENOENT.valueHere() -> NoSuchFileException(file)
        Errno.EEXIST.valueHere() -> FileAlreadyExistsException(file)
        Errno.ELOOP.valueHere() if !followLinks -> IOException("$words $NO_LINKS_FOLLOWED")
        else -> FileSystemException(file, null, words)
    }
}

/** Removes the file made at [path] while it is still the one [key] tells. */
private fun removeQuietly(
    path: Path,
    key: FileKey?,
) {
    if (key != null && fileKeyOrNull(path, followLinks = false) == key) deleteQuietly(path)
}

private fun deleteQuietly(path: Path) {
    try {
        fileCalls.delete(path, mustExist = false)
    } catch (_: Exception) {
        // The failure that led here is the one to tell.
    }
}

/** [openReached] where nothing can be held, the file reached by its name for each call. */
private fun openByPath(
    path: Path,
    followLinks: Boolean,
    permissions: Int?,
    newMode: Int,
    use: OpenedFor,
): Reached {
    val nio = path.toNio()
    if (use.regularOnly) {
        val type = typeOrNull(path, followLinks)
        // A link that is not followed is left to the open to refuse.
        if (type != null && type != FileType.Symlink && type != FileType.Regular) throw NotRegularFileFailure(type)
    }
    val creating = if (use.mustBeNew) StandardOpenOption.CREATE_NEW else StandardOpenOption.CREATE
    val options = use.options + creating + linkOptions(followLinks)
    val open = { FileChannel.open(nio, options, *creationAttributes(permissions ?: newMode)) }
    // Java cannot ask a channel for its file key, so the path's is read before the open, of a file made first.
    val key = if (use.keyed) {
        if (keyAt(path, followLinks) == PathKey.Missing) open().close()
        (keyAt(path, followLinks) as? PathKey.Found)?.key
    } else {
        null
    }
    val channel = open()
    val reach = FileReach(path, held = null)
    try {
        if (permissions != null) reach.setPermissions(permissions)
    } catch (e: Exception) {
        channel.close()
        throw e
    }
    return Reached(channel, reach, key)
}
