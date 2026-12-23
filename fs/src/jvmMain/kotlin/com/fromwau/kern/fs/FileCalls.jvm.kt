package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual val fileCalls: FileCalls = FfmFileCalls()

/**
 * A folder listed through Linux's `getdents64`, which tells a failed read from the end where `File.list` answers a
 * short listing. [read] reads each entry, [FfmFiles.readEntry] when null.
 */
internal class FfmFileCalls(
    private val read: ((FolderStream) -> FolderRead)? = null,
) : JavaFileCalls() {
    override fun list(folder: Path): Collection<Path> {
        val calls = FfmFiles.calls()
        val stream = calls.openFolderStream(folder)
        try {
            return calls.readNames(stream, folder, read ?: calls::readEntry).map { folder / it }
        } finally {
            calls.closeFolderStream(stream)
        }
    }

    override fun renameAsNamed(
        from: Path,
        to: Path,
    ) {
        FfmFiles.calls().rename(from, to)?.let { throw it }
    }
}
