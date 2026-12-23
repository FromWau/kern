package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.fromSystemBytes

/**
 * What decides whether a write may replace a file with a renamed copy without losing anything; [ownedByCurrentUser]
 * is null where the platform does not say who owns the file, as Node on Windows without `node:ffi`.
 */
internal data class FileIdentity(
    val linkCount: Long,
    val ownedByCurrentUser: Boolean?,
    val carriesAttributes: Boolean = false,
) {
    val hasOtherLinks: Boolean get() = linkCount > 1
}

/**
 * Gives [to] the ACL and extended attributes of [from], following symlinks, and takes off any [from] does not have.
 * False when one could not be read, set or taken off; true, copying nothing, where this platform reaches none.
 */
internal expect fun copyAttributes(
    from: Path,
    to: Path,
): Boolean

/** One file's extended attributes of every namespace, a link to it followed; null or false where a call failed. */
internal interface AttributeStore {
    /** The attribute names as the file system keeps them, none where it keeps none. */
    fun names(): List<OsString>?

    fun value(name: OsString): ByteArray?

    fun set(
        name: OsString,
        value: ByteArray,
    ): Boolean

    fun remove(name: OsString): Boolean
}

/** Gives [to] each attribute of [from] and takes off any [from] lacks; false where one could not be read or changed. */
internal fun copyAttributes(
    from: AttributeStore,
    to: AttributeStore,
): Boolean {
    val wanted = from.names() ?: return false
    val there = to.names() ?: return false
    // A folder's default ACL hands the new file one the old file may not have had.
    if ((there - wanted.toSet()).any { !to.remove(it) }) return false
    return wanted.all { name ->
        val value = from.value(name) ?: return@all false
        // An SELinux label the copy already has may be one this user is not allowed to set.
        to.value(name)?.contentEquals(value) == true || to.set(name, value)
    }
}

/** Whether the file holds an attribute besides its security labels; true where they cannot be read, to be safe. */
internal fun AttributeStore.carriesAttributes(): Boolean = names()?.holdsMoreThanSecurityLabels() ?: true

/** The names in a `listxattr` list, each ended by a NUL, as their bytes. */
internal fun ByteArray.attributeNames(): List<OsString> {
    val names = mutableListOf<OsString>()
    var start = 0
    for (index in indices) {
        if (this[index] != NUL) continue
        if (index > start) names += OsString.fromSystemBytes(copyOfRange(start, index))
        start = index + 1
    }
    return names
}

private const val NUL: Byte = 0

/** Whether these attribute names hold one besides `security.*`, which SELinux puts on every file. */
internal fun List<OsString>.holdsMoreThanSecurityLabels(): Boolean = any { !it.startsWithText("security.") }

/**
 * [path]'s link count and whether this process's user owns it, following symlinks; null when the link count cannot be
 * read.
 */
internal expect fun fileIdentity(path: Path): FileIdentity?

/**
 * [fileIdentity] read from [fileInfoAt], with [carriesAttributes] asked of [path] once that was read; null where the
 * lookup failed or the platform does not say the link count.
 */
internal fun identityFromInfo(
    path: Path,
    carriesAttributes: (Path) -> Boolean = { false },
): FileIdentity? {
    val info = try {
        fileInfoAt(path)
    } catch (_: Exception) {
        return null
    }
    return identityOf(info) { carriesAttributes(path) }
}

/** The [FileIdentity] [info] tells, with [carriesAttributes] asked once that is known; null without a link count. */
internal fun identityOf(
    info: FileInfo,
    carriesAttributes: () -> Boolean = { false },
): FileIdentity? = FileIdentity(
    linkCount = info.links?.toLong() ?: return null,
    ownedByCurrentUser = info.ownedByMe,
    carriesAttributes = carriesAttributes(),
)

/** Whether [first] and [second] reach one file, following symlinks; false when either cannot be looked up. */
internal expect fun isSameFile(
    first: Path,
    second: Path,
): Boolean

/**
 * Forces [directory]'s entries, such as a rename just made in it, to disk where the platform can. Null on success
 * or where it cannot be done.
 */
internal expect fun syncDirectory(directory: Path): Exception?

/** Whether a rename over an existing file is known to replace it in one step on this platform. */
internal expect val renameReplacesAtomically: Boolean
