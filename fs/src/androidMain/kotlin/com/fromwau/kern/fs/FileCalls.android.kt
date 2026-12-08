package com.fromwau.kern.fs

import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.Paths
import kotlinx.io.files.Path

internal actual val fileCalls: FileCalls = NioFileCalls

/**
 * kotlinx-io's calls, but a folder listed through java.nio, whose listing fails on a failed read where `File.list`
 * answers a short one.
 */
internal object NioFileCalls : FileCalls by KotlinxFileCalls {
    override fun list(folder: Path): Collection<Path> = try {
        Files.newDirectoryStream(Paths.get(folder.toString())).use { entries ->
            entries.map { Path(folder, it.fileName.toString()) }
        }
    } catch (e: DirectoryIteratorException) {
        throw e.cause ?: e
    }
}
