package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import kotlinx.io.files.Path

// Read before the gate, so a browser reaches the gate rather than a Node call.
internal actual val fileCalls: FileCalls = object : FileCalls {
    override fun list(folder: Path): Collection<Path> =
        nodeCall(folder) { nodeFs.folderNames(folder.toString()) }.map { Path(folder, it) }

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
    ) = nodeCall(from) { nodeFs.renameSync(from.toString(), to.toString()) }
}

/** Removes the file, link or empty folder at [path], a link as itself; throws why it could not. */
internal fun removeEntry(path: Path) {
    val folder = nodeCall(path) { nodeFs.lstatSync(path.toString(), bigintStats) }.fileType() == FileType.Directory
    nodeCall(path) { if (folder) nodeFs.rmdirSync(path.toString()) else nodeFs.unlinkSync(path.toString()) }
}
