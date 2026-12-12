package com.fromwau.kern.fs

import kotlinx.io.files.Path

// The removal is tried again where the failure is typed by its code, which kotlinx-io's exception is not.
internal actual fun whyNotDeleted(
    path: Path,
    failure: Exception,
): Exception? = try {
    removeEntry(path)
    null
} catch (e: OsCallFailure) {
    e
}

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    nodeCall(path) { nodeFs.mkdirSync(path.toString(), mode) }
    FolderMade.Made
} catch (e: OsCallFailure) {
    FolderMade.Refused(e)
}
