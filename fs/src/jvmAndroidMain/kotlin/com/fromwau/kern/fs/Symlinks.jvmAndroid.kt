package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.NotLinkException
import java.nio.file.StandardCopyOption

// A name java.nio cannot parse, as Windows refuses one holding `<` or `?`, can be no link, nor one with a trailing
// separator, through which a lookup follows a link.
internal actual fun isSymlink(path: Path): Boolean = try {
    !path.hasTrailingSeparator && Files.isSymbolicLink(path.toNio())
} catch (_: InvalidPathException) {
    false
}

/**
 * What the symlink [path] holds, as written, a trailing slash kept: [readLinkTarget] without typing a java.nio failure
 * by the way to [path], so the lookup that types failures that way can read links without coming back to itself.
 */
internal expect fun linkTargetAsWritten(path: Path): OsString

/** [readLinkTarget] through java.nio, which keeps no trailing slash of the target. */
internal fun readLinkTargetByNio(path: Path): OsString = try {
    Files.readSymbolicLink(path.toNio()).toKernPath().toOsString()
} catch (e: NotLinkException) {
    throw OsCallFailure(SystemCause.InvalidInput, path, "not a link", Errno.EINVAL.valueHere(), e)
}

internal actual fun deleteLink(path: Path): Exception? = try {
    nioCall(path, followLast = false) { Files.delete(path.toNioAsNamed()) }
    null
} catch (e: Exception) {
    e
}

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = try {
    val _ = nioCall(path, followLast = false) {
        nioCall(target, followLast = false) {
            Files.move(path.toNio(), target.toNio(), LinkOption.NOFOLLOW_LINKS, StandardCopyOption.ATOMIC_MOVE)
        }
    }
    null
} catch (e: Exception) {
    e
}

/**
 * A link's target from java.nio's [exact] bytes, which lack a trailing slash, and [text], the same link read as text
 * by a second call: [text], slash kept, where it is [exact] with slashes after; else [exact], as when the link was
 * replaced between the two reads.
 */
internal fun targetKeepingTrailingSlash(
    exact: OsString,
    text: String?,
): OsString {
    val trimmed = text?.trimEnd('/') ?: return exact
    return if (trimmed.isNotEmpty() && OsString(trimmed) == exact) OsString(text) else exact
}

/** [createLink] through java.nio, which stores no trailing slash of [target]. */
internal fun createLinkByNio(
    path: Path,
    target: Path,
): Exception? = try {
    val _ = nioCall(path, followLast = false) { Files.createSymbolicLink(path.toNio(), target.toNioAsGiven()) }
    null
} catch (e: Exception) {
    e
}

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = try {
    val _ = nioCall(path, followLast = false) {
        nioCall(target, followLast = false) { Files.createLink(path.toNio(), target.toNio()) }
    }
    null
} catch (e: Exception) {
    e
}

internal actual fun realPath(path: Path): Path = try {
    nioCall(path, followLast = true) { path.toNio().toRealPath().toKernPath() }
} catch (e: FileSystemException) {
    // java.nio types no ENAMETOOLONG, and a short path through links can have a real one past the limit.
    val cause = path.wayCauseOrNull(followLast = true, spelledWhole = true) ?: throw e
    throw OsCallFailure(cause, path, e.reason ?: cause.name, cause = e)
}

internal actual val systemTakesDotDotByName: Boolean = hostFlavour == Flavour.Windows

internal actual val linkAboveRootRefused: Boolean = hostFlavour == Flavour.Windows
