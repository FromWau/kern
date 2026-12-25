package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.entry
import com.fromwau.kern.path.toKernPath
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path as JavaPath
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileAttribute
import java.nio.file.attribute.FileTime
import kotlin.time.Instant

/**
 * [os] with [path]'s exact text where it has one, else [nio] with the java.nio path naming its bytes, its failures
 * typed as [nioCall] types them: Android's `Os` types each failure by its errno but reaches a name only through text
 * JNI encodes as UTF-8, java.nio by its bytes. [followLast] says whether the call follows a link at the last name.
 */
internal inline fun <T> byOsOrNio(
    path: Path,
    followLast: Boolean,
    os: (String) -> T,
    nio: (JavaPath) -> T,
): T {
    val text = path.toStringOrNull()
    return if (text != null) os(text) else nioCall(path, followLast) { nio(path.toNio()) }
}

/**
 * Runs [call], a java.nio call on [path] that follows a link at the last name when [followLast]. A failure java.nio
 * gives no type, as Android's libcore gives none but EACCES, ENOENT and EEXIST and the JDK none to ELOOP, is typed by
 * what kern's own lookup of the way to [path] finds there, as [wayCauseOrNull] looks. The tree can change between
 * the failed call and that lookup, so the cause describes the tree a moment later.
 */
internal inline fun <T> nioCall(
    path: Path,
    followLast: Boolean,
    call: () -> T,
): T = try {
    call()
} catch (e: FileSystemException) {
    throw e.typedAt(path, followLast)
}

/** This failure typed by what the way to [path] holds, or itself where it has a type or the way holds nothing. */
internal fun FileSystemException.typedAt(
    path: Path,
    followLast: Boolean,
): Exception {
    if (platformCause() != SystemCause.Other) return this
    val cause = path.wayCauseOrNull(followLast) ?: return this
    return OsCallFailure(cause, path, reason ?: cause.name, cause = this)
}

/**
 * What looking [this] path up meets on the way, found by java.nio lookups of one name at a time from folders that are
 * no links: [SystemCause.NotFound] where a name with more after it, or written with a trailing slash, is no folder, as
 * `ENOTDIR` says, and [SystemCause.Loop] past [LINKS_FOLLOWED] links, as `ELOOP` says. A link at the last name is
 * followed only when [followLast]. With [spelledWhole], for a call that names the whole way with no link on it, a way
 * that reaches [PATH_MAX_BYTES] so is [SystemCause.NameTooLong]. Null where the way holds none of these, or a lookup
 * on it fails.
 */
internal fun Path.wayCauseOrNull(
    followLast: Boolean,
    spelledWhole: Boolean = false,
): SystemCause? {
    // No call through nioCall here: it would come back to this lookup for a failure of its own.
    val start = try {
        if (isAbsolute) this else Path(".").toNio().toRealPath().toKernPath() / this
    } catch (_: Exception) {
        return null
    }
    val names = ArrayDeque(start.steps() + folderOnlyEnd(toOsString()))
    var current = start.root()
    var followed = 0
    while (names.isNotEmpty()) {
        val next = current.entry(names.removeFirst())
        val last = names.isEmpty()
        if (spelledWhole && next.encodedBytes().size >= PATH_MAX_BYTES) return SystemCause.NameTooLong
        val found = try {
            Files.readAttributes(next.toNio(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: Exception) {
            return null
        }
        when {
            found.isSymbolicLink && (followLast || !last) -> {
                if (++followed > LINKS_FOLLOWED) return SystemCause.Loop
                val target = try {
                    linkTargetAsWritten(next)
                } catch (_: Exception) {
                    return null
                }
                val targetPath = Path(target)
                current = folderAfterLink(current, targetPath) ?: return null
                names.addAll(0, targetPath.steps() + folderOnlyEnd(target))
            }
            !last && !found.isDirectory -> return SystemCause.NotFound
            else -> current = next
        }
    }
    return null
}

/** [pinFolder] where java.nio has no open that holds a folder: nothing is held, the key read as an open sees it. */
internal fun pinFolderByNio(path: Path): FolderPin {
    val attributes = try {
        nioCall(path, followLast = false) {
            Files.readAttributes(path.toNio(), "unix:dev,ino,mode", LinkOption.NOFOLLOW_LINKS)
        }
    } catch (e: Exception) {
        // As ENOENT, ENOTDIR and ELOOP are natively.
        if (e.ioCause() == SystemCause.NotFound || e.ioCause() == SystemCause.Loop) throw LevelMoved(path)
        throw e
    }
    if (fileTypeOfMode(attributes["mode"] as Int) != FileType.Directory) throw LevelMoved(path)
    return FolderPin(attributes.fileKey()) {}
}

/** [ownFileTypeAt] through java.nio: null where nothing is there, as for ENOENT and ENOTDIR natively. */
internal fun ownFileTypeByNio(path: Path): FileType? = try {
    nioCall(path, followLast = false) { nioFileInfo(path.toNio(), followLinks = false).type }
} catch (e: Exception) {
    if (e.ioCause() == SystemCause.NotFound) null else throw e
}

/** [createFolder] through java.nio, with the permission bits [mode] where the file system has them. */
internal fun nioCreateFolder(
    path: JavaPath,
    mode: Int,
): FolderMade = try {
    Files.createDirectory(path, *creationAttributes(mode))
    FolderMade.Made
} catch (e: FileAlreadyExistsException) {
    FolderMade.Refused(alreadyExists = true, e)
}

// The unix view's mode, unlike the posix view's permissions, holds the setuid, setgid and sticky bits too.
private const val UNIX_MODE = "unix:mode"
private const val UNIX_GROUP = "unix:gid"

internal fun nioPermissionBits(path: JavaPath): Int = Files.getAttribute(path, UNIX_MODE) as Int and PERMISSION_BITS

internal fun nioSetPermissions(
    path: JavaPath,
    bits: Int,
) {
    Files.setAttribute(path, UNIX_MODE, bits)
}

// Files.isExecutable asks access(2) where there are posix permissions.
internal fun nioMayExecute(path: JavaPath): Boolean = Files.isExecutable(path)

internal fun nioGroupOf(path: JavaPath): Int = Files.getAttribute(path, UNIX_GROUP) as Int

internal fun nioSetGroupOf(
    path: JavaPath,
    group: Int,
) {
    Files.setAttribute(path, UNIX_GROUP, group)
}

/** Gives [to] the group [from] has, answering whether it could. */
internal fun nioCopyGroup(
    from: JavaPath,
    to: JavaPath,
): Boolean = try {
    val group = nioGroupOf(from)
    if (nioGroupOf(to) != group) nioSetGroupOf(to, group)
    true
} catch (_: Exception) {
    false
}

internal fun nioKeyAt(
    path: JavaPath,
    followLinks: Boolean = true,
): PathKey = try {
    PathKey.Found(Files.readAttributes(path, "unix:dev,ino", *linkOptions(followLinks)).fileKey())
} catch (_: NoSuchFileException) {
    PathKey.Missing
}

/** The [FileKey] in attributes the JDK's `unix` view read, `dev` and `ino` among them. */
internal fun Map<String, Any?>.fileKey(): FileKey = FileKey(device = get("dev") as Long, inode = get("ino") as Long)

/** [fileInfoAt] of [path] from the `unix` view, a link at it followed when [followLinks]. */
internal fun nioFileInfo(
    path: JavaPath,
    followLinks: Boolean,
): FileInfo = nioStatus(path, followLinks).info

// Not all of the view: that looks up the names of the owner and the group, which costs far more than the status.
private const val UNIX_STATUS = "unix:mode,size,lastModifiedTime,ctime,uid,nlink,dev,ino"

/** [nioFileInfo], with what tells what is at [path] from any other. */
internal fun nioStatus(
    path: JavaPath,
    followLinks: Boolean,
): EntryStatus {
    val attributes = Files.readAttributes(path, UNIX_STATUS, *linkOptions(followLinks))
    val mode = attributes["mode"] as Int
    val info = FileInfo(
        type = fileTypeOfMode(mode),
        size = attributes["size"] as Long,
        modifiedAt = (attributes["lastModifiedTime"] as FileTime).toKotlinInstant(),
        changedAt = (attributes["ctime"] as FileTime).toKotlinInstant(),
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = (attributes["uid"] as Int).toUInt().toLong() == effectiveUserId,
        links = attributes["nlink"] as Int,
    )
    return EntryStatus(info, attributes.fileKey())
}

/** Whose the entry at [path] is, a link there followed only when [followLinks]. */
internal fun nioOwner(
    path: JavaPath,
    followLinks: Boolean,
): EntryOwner {
    val attributes = Files.readAttributes(path, UNIX_STATUS, *linkOptions(followLinks))
    val mode = attributes["mode"] as Int
    val user = (attributes["uid"] as Int).toUInt().toLong()
    return EntryOwner(fileTypeOfMode(mode), attributes.fileKey(), user, mode and PERMISSION_BITS)
}

private fun FileTime.toKotlinInstant(): Instant = toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }

/** The option that keeps an open from following a link at the last name, when it may not. */
internal fun linkOptions(followLinks: Boolean): Array<LinkOption> =
    if (followLinks) emptyArray() else arrayOf(LinkOption.NOFOLLOW_LINKS)

// Applied only to a file the open creates.
internal fun creationAttributes(permissions: Int?): Array<FileAttribute<*>> = if (permissions != null) {
    arrayOf(createdWithMode(permissions))
} else {
    emptyArray()
}

/** What [keyAt] finds at a path. */
internal sealed interface PathKey {
    data class Found(val key: FileKey) : PathKey

    /** Nothing is at the path. */
    data object Missing : PathKey
}

/**
 * The key of the file at [path], a link at it followed only with [followLinks]; throws why it could not be read, unless
 * nothing is there.
 */
internal fun keyAt(
    path: Path,
    followLinks: Boolean = true,
): PathKey = nioKeyAt(path.toNio(), followLinks)
