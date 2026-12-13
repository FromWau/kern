package com.fromwau.kern.fs

import com.fromwau.kern.text.InternalKernApi
import kotlinx.io.files.Path

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.symlinkSync(target.toString(), path.toString()) } }

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.linkSync(target.toString(), path.toString()) } }

internal actual fun isSymlink(path: Path): Boolean = typeOrNull(path, followLinks = false) == FileType.Symlink

internal actual fun readLinkText(path: Path): String = nodeCall(path) { nodeFs.readlinkSync(path.toString()) }

internal actual fun deleteLink(path: Path): Exception? =
    failureOrNull { nodeCall(path) { nodeFs.unlinkSync(path.toString()) } }

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = failureOrNull { nodeCall(path) { nodeFs.renameSync(path.toString(), target.toString()) } }

internal actual fun realPath(path: Path): Path = Path(nodeCall(path) { nodeFs.nativeRealPath(path.toString()) })

@InternalKernApi
public actual fun Path.systemName(): String = toString()
