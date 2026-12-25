@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.cPath
import com.fromwau.kern.path.fromSystemBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import kotlinx.io.RawSource
import platform.posix.DIR
import platform.posix.closedir
import platform.posix.dirent
import platform.posix.errno
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.set_posix_errno
import platform.posix.strlen

internal actual val fileCalls: FileCalls = PosixFileCalls()

/** The C library's calls, a folder listed by [calls]. */
internal class PosixFileCalls(private val calls: PosixCalls = NativeCalls) : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> = calls.namesAt(folder).map { folder / it }

    override fun delete(
        path: Path,
        mustExist: Boolean,
    ) {
        if (memScoped { remove(cPath(path)) } == 0) return
        val failure = errnoFailure(about = path)
        if (mustExist || failure.ioCause != SystemCause.NotFound) throw failure
    }

    override fun move(
        from: Path,
        to: Path,
    ) {
        if (memScoped { rename(cPath(from), cPath(to)) } != 0) throw errnoFailure(about = from)
    }
}

/** The names this stream reads, `.` and `..` left out, each read by [read]; the stream is closed after. */
internal fun CPointer<DIR>.namesThenClosed(
    read: (CPointer<DIR>) -> CPointer<dirent>?,
): Answer<List<OsString>> = try {
    folderNames {
        // readdir answers null both at the end and on a failure, which only errno tells apart.
        set_posix_errno(0)
        val entry = read(this)
        when {
            entry != null -> FolderRead.Entry(OsString.fromSystemBytes(entry.pointed.d_name.bytesToNul()))
            errno != 0 -> FolderRead.Failed(errno)
            else -> FolderRead.End
        }
    }
} finally {
    closedir(this)
}

/** The bytes of the C string at this pointer, up to its NUL. */
internal fun CPointer<ByteVar>.bytesToNul(): ByteArray = readBytes(strlen(this).convert())
