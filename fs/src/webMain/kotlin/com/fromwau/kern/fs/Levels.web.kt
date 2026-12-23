@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

// Node has no call that opens a name inside an open folder, so a folder being removed is reached by its path.
internal actual fun holdFolder(path: Path): HeldFolder = holdFolderByPath(path)

internal actual fun pinFolder(path: Path): FolderPin {
    if (hostOs == HostOs.Windows) return FolderPin(key = null) {}
    val constants = nodeFs.constants
    val flags = constants.O_RDONLY or (constants.O_DIRECTORY ?: 0) or (constants.O_NOFOLLOW ?: 0)
    val fd = try {
        nodeCall(path) { nodeFs.openSync(path.toNodeBuffer(), flags, 0) }
    } catch (e: OsCallFailure) {
        throw if (e.errno?.meansFolderMoved() == true) LevelMoved(path) else e
    }
    val key = try {
        nodeCall(path) { nodeFs.fstatSync(fd, bigintStats) }.fileKey()
    } catch (e: Exception) {
        closeQuietly(fd)
        throw e
    }
    return FolderPin(key) { closeQuietly(fd) }
}

// Node has no call that opens a name inside an open folder, so a writer reaches each folder by its path.
internal actual fun openLevel(path: Path): Level = openPathLevel(path)
