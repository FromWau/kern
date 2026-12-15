package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toNodeBuffer

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    nodeCall(path) { nodeFs.mkdirSync(path.toNodeBuffer(), mode) }
    FolderMade.Made
} catch (e: OsCallFailure) {
    FolderMade.Refused(e)
}
