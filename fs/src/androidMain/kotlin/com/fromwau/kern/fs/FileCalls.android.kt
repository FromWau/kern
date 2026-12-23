package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.path.toKernPath
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files

internal actual val fileCalls: FileCalls = NioFileCalls

/** A folder listed through java.nio, whose listing fails on a failed read where `File.list` answers a short one. */
internal object NioFileCalls : JavaFileCalls() {
    override fun list(folder: Path): Collection<Path> = try {
        nioCall(folder, followLast = true) {
            Files.newDirectoryStream(folder.toNio()).use { entries ->
                entries.map { folder / it.fileName.toKernPath() }
            }
        }
    } catch (e: DirectoryIteratorException) {
        throw e.cause ?: e
    }

    // Os.rename takes only text, so a path that is none still goes through java.nio, which drops the separator.
    override fun renameAsNamed(
        from: Path,
        to: Path,
    ) = renameOver(from, to)
}
