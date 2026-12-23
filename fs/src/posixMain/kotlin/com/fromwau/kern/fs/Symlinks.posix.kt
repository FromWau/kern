@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.path.fromSystemBytes
import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import platform.posix.PATH_MAX
import platform.posix.link
import platform.posix.realpath
import platform.posix.rename
import platform.posix.symlink
import platform.posix.unlink

internal actual fun readLinkTarget(path: Path): OsString = readLinkWith(about = path) { buffer, size ->
    reaching(
        path,
        followLast = false,
        direct = { readLinkAt(WORKING_DIRECTORY, path.toOsString(), buffer, size) },
        held = { folder, name -> readLinkAt(folder, name, buffer, size) },
    )
}

/** What the symlink [name] in the folder open as [folder] holds, as written, [about] naming it in a failure. */
internal fun readLinkIn(
    folder: Int,
    name: OsString,
    about: Path,
): OsString = readLinkWith(about) { buffer, size -> readLinkAt(folder, name, buffer, size) }

/** The link target [read] puts in the buffer it is given, answering its length or -1; [about] names the link. */
internal fun readLinkWith(
    about: Path,
    read: (buffer: CPointer<ByteVar>, size: Int) -> Int,
): OsString = memScoped {
    val buffer = allocArray<ByteVar>(PATH_MAX)
    // The target comes without a terminating NUL, and one that fills the buffer may have been cut short.
    val length = read(buffer, PATH_MAX)
    if (length < 0) throw errnoFailure(about = about)
    if (length >= PATH_MAX) throw OsCallFailure(SystemCause.Other, about, "link target longer than $PATH_MAX bytes")
    OsString.fromSystemBytes(buffer.readBytes(length))
}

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
