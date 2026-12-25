@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import platform.posix.PATH_MAX
import platform.posix.link
import platform.posix.realpath
import platform.posix.rename
import platform.posix.symlink
import platform.posix.unlink

internal actual fun readLinkTarget(path: Path): OsString = NativeCalls.linkTargetAt(path)

internal actual fun deleteLink(path: Path): Exception? =
    if (memScoped { unlink(cPath(path)) } == 0) null else errnoFailure(about = path)

internal actual fun moveLink(
    path: Path,
    target: Path,
): Exception? = if (memScoped { rename(cPath(path), cPath(target)) } == 0) null else errnoFailure(about = path)

internal actual fun createLink(
    path: Path,
    target: Path,
): Exception? = if (memScoped { symlink(cPath(target), cPath(path)) } == 0) null else errnoFailure(about = path)

@InternalKernApi
public actual fun createHardLink(
    path: Path,
    target: Path,
): Exception? = if (memScoped { link(cPath(target), cPath(path)) } == 0) null else errnoFailure(about = path)

internal actual fun realPath(path: Path): Path = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    realpath(cPath(path), buffer) ?: throw errnoFailure(about = path)
    Path(OsString.fromSystemBytes(buffer.bytesToNul()))
}

internal actual val systemTakesDotDotByName: Boolean = false

internal actual val linkAboveRootRefused: Boolean = false
