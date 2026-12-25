package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes
import kotlin.time.Instant

/**
 * The C library's file calls on Linux and Apple in plain types, so that what fs does with them is written once for
 * Kotlin/Native and the JVM. A name is read from the folder open as `folder`, or from the working directory where that
 * is [workingDirectory], so a whole path can stand for a name there.
 */
internal interface PosixCalls {
    /** What stands for the working directory in place of an open folder. */
    val workingDirectory: Int

    /** The flag that keeps an open from following a link at the last name. */
    val noFollow: Int

    /**
     * The flags that open a folder only to look names up in it, a link at its last name refused, which needs no read
     * permission where the system allows.
     */
    val searchOpen: Int

    /** The flags that open a folder to list it, a link at its last name refused. */
    val listOpen: Int

    /**
     * The flags that open a folder to keep it and what is in it in reach, as Rust's `Dir::open_for_traversal` does, a
     * link at its last name refused.
     */
    val traversalOpen: Int

    /** The effective user this process runs as, or null where it cannot be told. */
    val user: Long?

    /** `openat`, a file it creates getting [mode], made again after EINTR: the descriptor, or the errno negated. */
    fun openAt(
        folder: Int,
        name: OsString,
        flags: Int,
        mode: Int = 0,
    ): Int

    /** `close`, a failure ignored. */
    fun close(descriptor: Int)

    /** `fstat`. */
    fun statusOf(descriptor: Int): Answer<PosixStatus>

    /** `fstatat`, a link at the last name followed only with [followLast]. */
    fun statusAt(
        folder: Int,
        name: OsString,
        followLast: Boolean,
    ): Answer<PosixStatus>

    /** `readlinkat`: what the link holds, cut at [room] bytes. */
    fun readLinkAt(
        folder: Int,
        name: OsString,
        room: Int,
    ): Answer<ByteArray>

    /** `mkdirat`: 0, or the errno negated, as each call below that gives nothing answers. */
    fun makeFolderAt(
        folder: Int,
        name: OsString,
        mode: Int,
    ): Int

    /** `unlinkat`: removes the empty folder at the name when [isFolder], otherwise the file or link. */
    fun removeAt(
        folder: Int,
        name: OsString,
        isFolder: Boolean,
    ): Int

    /** `renameat`, replacing a file or link at [to]. */
    fun renameAt(
        fromFolder: Int,
        from: OsString,
        toFolder: Int,
        to: OsString,
    ): Int

    /** Renames [from] to [to] in one step that refuses a taken [to]. */
    fun renameExclusiveAt(
        folder: Int,
        from: OsString,
        to: OsString,
    ): Int

    /** `symlinkat`: makes [name] a link holding [target] as given. */
    fun symlinkAt(
        target: OsString,
        folder: Int,
        name: OsString,
    ): Int

    /** Every name in the folder open as [descriptor] with [listOpen], `.` and `..` left out, however often asked. */
    fun namesIn(descriptor: Int): Answer<List<OsString>>

    /** Where the system says the folder open as [descriptor] is, or null where it does not. */
    fun placeOf(descriptor: Int): Path?

    /** The system's own words for [errno]. */
    fun reason(errno: Int): String
}

/** What a call gave, or the errno it failed with. */
internal sealed interface Answer<out T> {
    class Given<T>(val value: T) : Answer<T>

    class Failed(val errno: Int) : Answer<Nothing>
}

/** The fields of a `struct stat` fs reads: [key] tells the file from any other, and [mode] holds its type too. */
internal class PosixStatus(
    val key: FileKey,
    val mode: Int,
    val links: Int,
    val user: Long,
    val size: Long,
    val modifiedAt: Instant,
    val changedAt: Instant,
) {
    val type: FileType get() = fileTypeOfMode(mode)

    /** This status as [Path.info] describes it to the user [me]. */
    fun toFileInfo(me: Long?): FileInfo = FileInfo(
        type = type,
        size = size,
        modifiedAt = modifiedAt,
        changedAt = changedAt,
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = me?.let { it == user },
        links = links,
    )

    fun toEntryOwner(): EntryOwner = EntryOwner(type, key, user, mode and PERMISSION_BITS)
}

/** [errno] from a call on [about] as the failure fs types by its cause. */
internal fun PosixCalls.failure(
    errno: Int,
    about: Path,
): OsCallFailure = OsCallFailure(SystemCause.ofErrno(errno), about, reason(errno), errno)

/** What this answer holds, or throws why it holds nothing, [about] naming the file in that. */
internal fun <T> Answer<T>.orThrow(
    calls: PosixCalls,
    about: Path,
): T = when (this) {
    is Answer.Given -> value
    is Answer.Failed -> throw calls.failure(errno, about)
}

internal fun <T : Any> Answer<T>.orNull(): T? = (this as? Answer.Given)?.value

/** Why a call on [about] that answered [answer] failed, or null where it did not. */
internal fun PosixCalls.failureOrNull(
    answer: Int,
    about: Path,
): OsCallFailure? = if (answer < 0) failure(-answer, about) else null

/** The status of [path], read from the folder open as [from], a link at its last name followed with [followLinks]. */
internal fun PosixCalls.lookUp(
    path: Path,
    followLinks: Boolean,
    from: Int = workingDirectory,
): Answer<PosixStatus> = reachingFor(path, followLinks, from) { folder, name -> statusAt(folder, name, followLinks) }

/** [lookUp], throwing why [path] could not be looked up. */
internal fun PosixCalls.statusOf(
    path: Path,
    followLinks: Boolean,
): PosixStatus = lookUp(path, followLinks).orThrow(this, about = path)

internal fun PosixCalls.infoAt(
    path: Path,
    followLinks: Boolean,
): FileInfo = statusOf(path, followLinks).toFileInfo(user)

/** What the file open as [descriptor] is, or throws why it could not be read, [about] naming it in that. */
internal fun PosixCalls.infoOf(
    descriptor: Int,
    about: Path,
): FileInfo = statusOf(descriptor).orThrow(this, about).toFileInfo(user)

/** What the symlink [path] holds, as written, or throws why it cannot be read; more than [room] bytes are refused. */
internal fun PosixCalls.linkTargetAt(
    path: Path,
    room: Int = PATH_MAX_BYTES,
): OsString = linkTarget(path, room) {
    reachingFor(path, followLast = false) { folder, name -> readLinkAt(folder, name, room) }
}

/** [linkTargetAt] of the link [name] in the folder open as [folder], [about] naming it in a failure. */
internal fun PosixCalls.linkTargetIn(
    folder: Int,
    name: OsString,
    about: Path,
): OsString = linkTarget(about, PATH_MAX_BYTES) { readLinkAt(folder, name, PATH_MAX_BYTES) }

private inline fun PosixCalls.linkTarget(
    about: Path,
    room: Int,
    read: () -> Answer<ByteArray>,
): OsString {
    val target = read().orThrow(this, about)
    // One that fills the buffer may have been cut short.
    if (target.size >= room) throw OsCallFailure(SystemCause.Other, about, "link target longer than $room bytes")
    return OsString.fromSystemBytes(target)
}
