package com.fromwau.kern.fs

import com.fromwau.kern.host.effectiveUserId
import com.fromwau.kern.path.Path
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.FileTime
import kotlin.time.Instant
import java.nio.file.Path as JavaPath

/**
 * [os] with [path]'s exact text where it has one, else [nio] with the java.nio path naming its bytes: Android's `Os`
 * types each failure by its errno but reaches a name only through text JNI encodes as UTF-8, java.nio by its bytes.
 */
internal inline fun <T> byOsOrNio(
    path: Path,
    os: (String) -> T,
    nio: (JavaPath) -> T,
): T {
    val text = path.toStringOrNull()
    return if (text != null) os(text) else nio(path.toNio())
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

internal fun nioPermissionBits(path: JavaPath): Int = Files.getAttribute(path, UNIX_MODE) as Int and PERMISSION_BITS

internal fun nioSetPermissions(
    path: JavaPath,
    bits: Int,
) {
    Files.setAttribute(path, UNIX_MODE, bits)
}

// Files.isExecutable asks access(2) where there are posix permissions.
internal fun nioMayExecute(path: JavaPath): Boolean = Files.isExecutable(path)

/** Gives [to] the group [from] has, answering whether it could. */
internal fun nioCopyGroup(
    from: JavaPath,
    to: JavaPath,
): Boolean = try {
    val group = Files.getAttribute(from, "unix:gid")
    if (Files.getAttribute(to, "unix:gid") != group) Files.setAttribute(to, "unix:gid", group)
    true
} catch (_: Exception) {
    false
}

internal fun nioKeyAt(path: JavaPath): PathKey {
    if (!hasUnixView) return PathKey.Untold
    return try {
        PathKey.Found(Files.readAttributes(path, "unix:dev,ino").fileKey())
    } catch (_: NoSuchFileException) {
        PathKey.Missing
    }
}

/** The [FileKey] in attributes the JDK's `unix` view read, `dev` and `ino` among them. */
internal fun Map<String, Any?>.fileKey(): FileKey = FileKey(device = get("dev") as Long, inode = get("ino") as Long)

/** [fileInfoAt] of [path] from the `unix` view, a link at it followed when [followLinks]. */
internal fun nioFileInfo(
    path: JavaPath,
    followLinks: Boolean,
): FileInfo {
    val attributes = Files.readAttributes(path, "unix:*", *linkOptions(followLinks))
    val mode = attributes["mode"] as Int
    return FileInfo(
        type = fileTypeOfMode(mode),
        size = attributes["size"] as Long,
        modifiedAt = (attributes["lastModifiedTime"] as FileTime).toKotlinInstant(),
        changedAt = (attributes["ctime"] as FileTime).toKotlinInstant(),
        permissions = Permissions(mode and PERMISSION_BITS),
        ownedByMe = (attributes["uid"] as Int).toUInt().toLong() == effectiveUserId,
        links = attributes["nlink"] as Int,
    )
}

private fun FileTime.toKotlinInstant(): Instant = toInstant().let { Instant.fromEpochSeconds(it.epochSecond, it.nano) }
