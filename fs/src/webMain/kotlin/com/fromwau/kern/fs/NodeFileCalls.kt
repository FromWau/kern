@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.NodeBuffer

// Node's `fs` calls whose arguments are shaped in JavaScript, beyond what NodeFs declares.

/** Hands [path] to group [gid], its owner as it is (`-1`). */
internal fun NodeFs.chgrpSync(
    path: NodeBuffer,
    gid: Double,
) = changeGroup(this, path, gid)

/**
 * Sets the access and modification time of [path] to [seconds] since the epoch, which Node takes as a double. It is
 * passed as a numeric string, the one form Node does not replace by the current time when it is negative.
 */
internal fun NodeFs.utimesSync(
    path: NodeBuffer,
    seconds: Double,
) = setTimes(this, path, seconds)

/** [utimesSync] of the file open as [fd]. */
internal fun NodeFs.futimesSync(
    fd: Int,
    seconds: Double,
) = setDescriptorTimes(this, fd, seconds)

/** Reads up to [length] bytes from [position] into [buffer] without moving the file's own position; how many. */
internal fun NodeFs.readAtSync(
    fd: Int,
    buffer: NodeBuffer,
    length: Int,
    position: Double,
): Int = readFrom(this, fd, buffer, length, position)

/** The `f_type` of the file system holding [path], which Linux gives a magic number. */
internal fun NodeFs.fileSystemType(path: NodeBuffer): Double = typeOfFileSystem(this, path)

private fun changeGroup(
    fs: NodeFs,
    path: NodeBuffer,
    gid: Double,
): Unit = js("fs.chownSync(path, -1, gid)")

private fun setTimes(
    fs: NodeFs,
    path: NodeBuffer,
    seconds: Double,
): Unit = js("fs.utimesSync(path, String(seconds), String(seconds))")

private fun setDescriptorTimes(
    fs: NodeFs,
    fd: Int,
    seconds: Double,
): Unit = js("fs.futimesSync(fd, String(seconds), String(seconds))")

private fun readFrom(
    fs: NodeFs,
    fd: Int,
    buffer: NodeBuffer,
    length: Int,
    position: Double,
): Int = js("fs.readSync(fd, buffer, 0, length, position)")

private fun typeOfFileSystem(
    fs: NodeFs,
    path: NodeBuffer,
): Double = js("fs.statfsSync(path).type")
