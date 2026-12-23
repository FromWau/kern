@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import kotlin.js.ExperimentalWasmJsInterop

// Node opens no name in an open folder, but Linux leads /proc/self/fd to one.
internal actual fun openFolder(
    path: Path,
    followLast: Boolean,
    toList: Boolean,
): OpenFolder? {
    if (hostOs != HostOs.Linux || !procFoldersHere) return null
    val constants = nodeFs.constants
    val noFollow = if (followLast) 0 else constants.O_NOFOLLOW ?: 0
    val access = if (toList) constants.O_RDONLY else O_PATH
    val flags = access or (constants.O_DIRECTORY ?: 0) or noFollow
    return NodeFolder(nodeCall(path) { nodeFs.openSync(path.toNodeBuffer(), flags, 0) }, path)
}

/** A [ProcFolder] open as [fd], opened by [path], which names it in a failure. */
private class NodeFolder(
    private val fd: Int,
    private val path: Path,
) : ProcFolder(fd) {
    override fun status(): EntryStatus = nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.entryStatus()

    override fun ownStatusAt(path: Path): EntryStatus =
        nodeCall(path) { nodeFs.lstatSync(path.toNodeBuffer(), bigintStats) }.entryStatus()

    override fun close() = closeQuietly(fd)
}

internal fun NodeStats.entryStatus(): EntryStatus = EntryStatus(toFileInfo(), fileKey())

/** Linux's `O_PATH`, which Node's constants leave out: holds a folder that may be searched but not listed. */
private const val O_PATH = 0x200000
