package com.fromwau.kern.fs

import com.fromwau.kern.path.Path

internal actual val fileCalls: FileCalls = FfmFileCalls()

/** The calls by path on the JVM, a folder listed by [calls], or by the C library's own when null. */
internal class FfmFileCalls(private val calls: PosixCalls? = null) : JavaFileCalls() {
    // java.nio's File.list answers a short listing where a read fails.
    override fun list(folder: Path): Collection<Path> =
        (calls ?: FfmFiles.calls().posix).namesAt(folder).map { folder / it }

    override fun renameAsNamed(
        from: Path,
        to: Path,
    ) {
        FfmFiles.calls().rename(from, to)?.let { throw it }
    }
}
