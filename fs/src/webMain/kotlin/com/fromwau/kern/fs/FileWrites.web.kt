package com.fromwau.kern.fs

import kotlinx.io.files.Path

// The removal is tried again where the failure is typed by its code, which kotlinx-io's exception is not.
internal actual fun whyNotDeleted(
    path: Path,
    failure: Exception,
): Exception? = failureOrNull { removeEntry(path) }

internal actual fun createFolder(
    path: Path,
    mode: Int,
): FolderMade = try {
    nodeCall(path) { nodeFs.mkdirSync(path.toString(), mode) }
    FolderMade.Made
} catch (e: OsCallFailure) {
    FolderMade.Refused(e)
}
