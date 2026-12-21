@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer
import kotlinx.io.RawSource

// Read before the gate, so a browser reaches the gate rather than a Node call.
internal actual val fileCalls: FileCalls = object : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> =
        nodeCall(folder) { nodeFs.folderNames(folder.toNodeBuffer()) }.map { folder / it }

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        try {
            removeEntry(path)
        } catch (e: OsCallFailure) {
            if (mustExist || e.ioCause != SystemCause.NotFound) throw e
        }
    }

    override fun move(
        from: Path,
        to: Path,
    ) = nodeCall(from) { nodeFs.renameSync(from.toNodeBuffer(), to.toNodeBuffer()) }
}

/** Removes the file, link or empty folder at [path], a link as itself; throws why it could not. */
internal fun removeEntry(path: Path) {
    val buffer = path.toNodeBuffer()
    val folder = nodeCall(path) { nodeFs.lstatSync(buffer, bigintStats) }.fileType() == FileType.Directory
    nodeCall(path) { if (folder) nodeFs.rmdirSync(buffer) else nodeFs.unlinkSync(buffer) }
}
