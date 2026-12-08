package com.fromwau.kern.fs

import java.lang.foreign.MemorySegment
import kotlinx.io.files.Path

internal actual val fileCalls: FileCalls = FfmFileCalls()

/**
 * kotlinx-io's calls, but a folder listed through libc's `readdir`, which tells a failed read from the end where
 * `File.list` answers a short listing. [read] reads each entry, [FfmFiles.readEntry] when null.
 */
internal class FfmFileCalls(
    private val read: ((MemorySegment) -> FolderRead)? = null,
) : FileCalls by KotlinxFileCalls {
    override fun list(folder: Path): Collection<Path> {
        val calls = FfmFiles.calls()
        val stream = calls.openFolderStream(folder)
        try {
            return calls.readNames(stream, folder, read ?: calls::readEntry).map { Path(folder, it) }
        } finally {
            calls.closeFolderStream(stream)
        }
    }
}
