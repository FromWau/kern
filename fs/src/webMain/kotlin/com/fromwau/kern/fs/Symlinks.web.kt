@file:OptIn(InternalKernApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.host.valueHere
import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi

// On Windows Node's symlinkSync stores every absolute target behind `\\?\`, drops a trailing separator and decodes a
// target as UTF-8, so with node:ffi the link is made as Windows native makes it, and without it a target that is not
// UTF-8 is refused rather than stored changed.
internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? {
    if (hostOs != HostOs.Windows) return nodeSymlink(path, target)
    val windows = nodeWindowsOrNull ?: return notUtf8Target(path, target) ?: nodeSymlink(path, target)
    val folder = typeOrNull(linkedPath(path, target), followLinks = true) == FileType.Directory
    val stored = storedLinkTarget(target) { windows.fullPath(path.windowsSpelling()) }
    val code = windows.makeSymlink(windowsNameOf(path, windows), stored, folder)
    return if (code == 0) null else windowsFailure(code, path)
}

private fun nodeSymlink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.symlinkSync(target.toNodeBuffer(), path.toNodeBuffer()) } }

/** The refusal of a [target] that is not UTF-8, which [notUtf8At] reads as [NameProblem.NotUtf8]; null for UTF-8. */
internal fun notUtf8Target(
    path: Path,
    target: Path,
): OsCallFailure? {
    if (OsString.fromSystemBytes(target.encodedBytes()).toStringOrNull() != null) return null
    return OsCallFailure(SystemCause.InvalidInput, path, "symlink target not UTF-8", Errno.EILSEQ.valueHere())
}

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.linkSync(target.toNodeBuffer(), path.toNodeBuffer()) } }

internal actual fun isSymlink(path: Path): Boolean = typeOrNull(path, followLinks = false) == FileType.Symlink

internal actual fun readLinkTarget(path: Path): OsString = nodeCall(path) { nodeFs.linkTarget(path.toNodeBuffer()) }

internal actual fun deleteLink(path: Path): Exception? =
    failureOrNull { nodeCall(path) { nodeFs.unlinkSync(path.toNodeBuffer()) } }

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = try {
    moveReplacing(path, target)
    null
} catch (e: OsCallFailure) {
    e
} catch (e: LinkNotPutBack) {
    e
}

internal actual fun realPath(path: Path): Path = nodeCall(path) { nodeFs.nativeRealPath(path.toNodeBuffer()) }

internal actual val systemTakesDotDotByName: Boolean = hostFlavour == Flavour.Windows
