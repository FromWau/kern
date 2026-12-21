package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import com.fromwau.kern.path.toNodeBuffer
import com.fromwau.kern.text.InternalKernApi

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.symlinkSync(target.toNodeBuffer(), path.toNodeBuffer()) } }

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
): Exception? = failureOrNull { nodeCall(path) { nodeFs.renameSync(path.toNodeBuffer(), target.toNodeBuffer()) } }

internal actual fun realPath(path: Path): Path = nodeCall(path) { nodeFs.nativeRealPath(path.toNodeBuffer()) }

internal actual val systemTakesDotDotByName: Boolean = hostFlavour == Flavour.Windows
