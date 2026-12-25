package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import kotlinx.io.RawSource

internal actual val fileCalls: FileCalls = NioFileCalls

/**
 * The calls through java.nio and kern's own open. A folder is listed through java.nio, whose listing fails on a failed
 * read where `File.list` answers a short one.
 */
internal object NioFileCalls : FileCalls {
    override fun list(folder: Path): Collection<Path> = try {
        nioCall(folder, followLast = true) {
            Files.newDirectoryStream(folder.toNio()).use { entries ->
                entries.map { folder / it.fileName.toKernPath() }
            }
        }
    } catch (e: DirectoryIteratorException) {
        throw e.cause ?: e
    }

    override fun source(path: Path): RawSource = openFileSource(path)

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        val failure = deleteLink(path) ?: return
        if (!mustExist && failure.ioCause() == SystemCause.NotFound) return
        throw failure
    }

    override fun move(
        from: Path,
        to: Path,
    ) {
        // java.nio drops a trailing separator, with which rename(2) refuses a file put there since the folder was seen.
        // Os.rename keeps it, but takes only text, so a path that is none still loses it.
        if (from.hasTrailingSeparator || to.hasTrailingSeparator) return renameOver(from, to)
        moveLink(from, to)?.let { throw it }
    }
}
