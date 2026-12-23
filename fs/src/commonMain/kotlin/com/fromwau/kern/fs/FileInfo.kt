package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.text.InternalKernApi
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What is at this path, following symlinks, read in one lookup: its type, size, times, permissions and whether you own
 * it. [fileType], [fileSize], [modifiedAt] and [permissions] each answer one of these.
 *
 * ```kotlin
 * val info = secrets.info().getOrElse { return warn(it) }
 * if (info.ownedByMe == false) println("$secrets belongs to someone else")
 * ```
 *
 * @return the info; [FileError.NotFound] when nothing is there, or [FileError.Inaccessible] when it may not be looked
 *   up, on Windows with [SystemCause.LinkAboveRoot] for a link whose target climbs with `..` above the root of its
 *   drive, which Windows refuses to follow where Linux, macOS and WASI stay at the root.
 */
public fun Path.info(): Result<FileInfo, FileError.LookupError> = infoWith(::fileInfoAt)

/** [info] as [lookUp] reads it, which throws why it could not. */
internal fun Path.infoWith(lookUp: (Path) -> FileInfo): Result<FileInfo, FileError.LookupError> {
    refusedPath()?.let { return it }
    return try {
        val info = lookUp(withoutTrailingSeparator())
        if (mayName(info.type)) Ok(info) else Err(FileError.NotFound(this))
    } catch (e: Exception) {
        inaccessibleUnlessGone(e)
    }
}

/**
 * What [info] read at a path. Fields a platform cannot read are null: on Windows native [permissions] and [ownedByMe]
 * are, and on Windows' FAT [changedAt]. A Windows native device or pipe whose details Windows does not give has
 * [size] 0, [modifiedAt] 1601-01-01, Windows' zero time, and [links] null.
 *
 * @property type what is there, as [fileType] says.
 * @property size how many bytes a regular file holds; for anything else, what the platform reports.
 * @property modifiedAt when the content was last written, as [modifiedAt] says.
 * @property changedAt when the file's content or attributes last changed, such as its permissions or owner: the
 *   `ctime` of Linux and Apple, NTFS's change time on Windows native. kern never sets it, so a copy given an old
 *   [modifiedAt] still shows when it was made. Under WASI it is what the runtime reports as the change time: the
 *   `ctime` on Node, the file's birth time on wasmtime.
 * @property permissions the permission bits, as [permissions] gives them.
 * @property ownedByMe whether the user this process runs as owns the file, the one [currentUserId] names.
 * @property links how many hard links the file has, its names in all folders: `1` for a file with no other name. Null
 *   where the platform does not say.
 */
public data class FileInfo(
    val type: FileType,
    val size: Long,
    val modifiedAt: Instant,
    val changedAt: Instant?,
    val permissions: Permissions?,
    val ownedByMe: Boolean?,
    val links: Int?,
)

/**
 * The numeric id of the user this process runs as, its effective uid: the one [FileInfo.ownedByMe] compares a file's
 * owner with, and the one a peer asks for when it checks who is calling, such as D-Bus `EXTERNAL` authentication or
 * a polkit `unix-user` subject.
 *
 * ```kotlin
 * val uid = currentUserId() ?: return println("$socket: no numeric user id to authenticate with")
 * send("AUTH EXTERNAL ${hex(uid.toString())}")
 * ```
 *
 * Linux and Apple ask `geteuid`, and Android `Os.geteuid`. The JVM reads the owner of Linux's `/proc/self`, the
 * effective uid too; elsewhere, as on macOS, the JDK's `UnixSystem`, the real uid, the same unless the JVM was
 * started setuid.
 *
 * @return the uid, 0 for root, as the unsigned 32-bit number the system keeps. Null on Windows, native or JVM, where
 *   a user is a SID rather than a number, and on a JVM off Linux without the `jdk.security.auth` module.
 */
public fun currentUserId(): Long? = effectiveUserId

/** [info] of [path] from the platform's own lookup, following symlinks, throwing why it could not be read. */
internal expect fun fileInfoAt(path: Path): FileInfo

/** [fileInfoAt] of what is at [path] itself, a symlink there described as the link, throwing why it cannot be read. */
internal expect fun ownFileInfoAt(path: Path): FileInfo

/**
 * What is at [path] itself, a symlink being [FileType.Symlink], from one lookup that does not follow a link at the last
 * name; null when nothing is there, throwing why it could not be looked up.
 */
internal expect fun ownFileTypeAt(path: Path): FileType?

/** What [lookup] answers, or null when it fails for [SystemCause.NotFound]; any other failure is thrown. */
internal inline fun <T : Any> notFoundAsNull(lookup: () -> T): T? = try {
    lookup()
} catch (e: OsCallFailure) {
    if (e.ioCause == SystemCause.NotFound) null else throw e
}

/** What is at [path], a link followed only when [followLinks]; null when it cannot be looked up. */
internal fun typeOrNull(
    path: Path,
    followLinks: Boolean,
): FileType? = try {
    if (followLinks) fileInfoAt(path).type else ownFileTypeAt(path)
} catch (_: Exception) {
    null
}

/**
 * Whether [FileInfo.changedAt] tells when a file last changed. Under WASI it need not: wasmtime reports the file's
 * birth time as preview1's change time, and macOS moves a birth time back to an older modification time set on it.
 */
internal expect val changedAtIsChangeTime: Boolean

/** The coarsest step a file system keeps modification times in: FAT's two seconds. */
internal val COARSEST_TIME_STEP = 2.seconds

/**
 * Sets the modification time of [path], following symlinks, to [time], throwing why it could not, also when the file
 * system kept another time. Linux and Apple keep it to the microsecond and set the access time to it too; elsewhere it
 * is kept as finely as the platform keeps it. Node on x64 or arm64 with `node:ffi` leaves the access time and keeps
 * the nanosecond on Linux and macOS and the 100 nanoseconds Windows keeps on Windows; elsewhere on Node the time is
 * exact to about 240 nanoseconds and the access time is set too.
 */
@InternalKernApi
public fun setLastModified(
    path: Path,
    time: Instant,
) {
    setKeptModifiedTime(path, time, set = { writeLastModified(path, it) }, read = { fileInfoAt(path).modifiedAt })
}

/**
 * Sets [time] on [path] through [set] and throws when [read] then finds another time: a file system clamps a time it
 * cannot hold, ext4 one before 1901 and APFS one before 1677, and still answers success.
 */
internal inline fun setKeptModifiedTime(
    path: Path,
    time: Instant,
    set: (Instant) -> Unit,
    read: () -> Instant,
) {
    set(time)
    val kept = read()
    if ((kept - time).absoluteValue >= COARSEST_TIME_STEP) {
        throw OsCallFailure(SystemCause.Other, path, "the file system kept $kept, not $time")
    }
}

/** Sets the modification time of [path], following symlinks, to [time], throwing why the platform could not. */
internal expect fun writeLastModified(
    path: Path,
    time: Instant,
)

/**
 * [FileError.Refused] for [path], which this info describes, when someone besides this user may change it: another
 * user owns it, or its group or everyone else may write it, [asked] being the path the call was given. Null when only
 * this user may, and on a platform that says neither, such as Windows.
 */
internal fun FileInfo.untrustedAt(
    path: Path,
    asked: Path,
): FileError.Refused? {
    val why = when {
        ownedByMe == false -> RefusedBecause.OtherOwner
        permissions?.othersMayWrite == true -> RefusedBecause.OthersMayWrite
        else -> return null
    }
    return FileError.Refused(path, this, why, asked)
}

/**
 * [untrustedAt], or [FileError.Refused] with [RefusedBecause.OthersMayRead] when its group or everyone else may read
 * it: what a private [Writer] refuses of its root and of a file it reads.
 */
internal fun FileInfo.unprivateAt(
    path: Path,
    asked: Path,
): FileError.Refused? {
    untrustedAt(path, asked)?.let { return it }
    if (permissions?.othersMayRead != true) return null
    return FileError.Refused(path, this, RefusedBecause.OthersMayRead, asked)
}
