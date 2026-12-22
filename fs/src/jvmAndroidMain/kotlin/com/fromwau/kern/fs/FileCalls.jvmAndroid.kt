package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlinx.io.RawSource

/** The removal, rename and plain read on the JVM and Android, through java.nio and kern's own open. */
internal abstract class JavaFileCalls : FileCalls {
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
        if (from.hasTrailingSeparator || to.hasTrailingSeparator) return renameAsNamed(from, to)
        moveLink(from, to)?.let { throw it }
    }

    /** Renames [from] to [to] by rename(2), given both paths as written; throws why it could not. */
    protected abstract fun renameAsNamed(
        from: Path,
        to: Path,
    )
}
