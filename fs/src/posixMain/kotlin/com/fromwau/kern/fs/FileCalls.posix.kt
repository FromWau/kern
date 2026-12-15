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
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.set_posix_errno
import platform.posix.strlen

internal actual val fileCalls: FileCalls = PosixFileCalls()

/** The C library's calls, a folder listed by kern's own [readNames], which tells a failed read from the end. */
internal class PosixFileCalls(
    private val read: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
) : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> {
        val stream = memScoped { opendir(cPath(folder)) } ?: throw errnoFailure(about = folder)
        try {
            return readNames(stream, folder, read).map { folder / it }
        } finally {
            closedir(stream)
        }
    }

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

/**
 * The names [stream] reads, `.` and `..` left out, each read by [read]; throws why a read failed, [about] naming the
 * folder.
 */
internal fun readNames(
    stream: CPointer<DIR>,
    about: Path,
    read: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
): List<OsString> = folderNames(
    read = {
        // readdir answers null both at the end and on a failure, which only errno tells apart.
        set_posix_errno(0)
        val entry = read(stream)
        when {
            entry != null -> FolderRead.Entry(OsString.fromSystemBytes(entry.pointed.d_name.bytesToNul()))
            errno != 0 -> FolderRead.Failed(errno)
            else -> FolderRead.End
        }
    },
    failure = { errnoFailure(about, code = it) },
)

/** The bytes of the C string at this pointer, up to its NUL. */
internal fun CPointer<ByteVar>.bytesToNul(): ByteArray = readBytes(strlen(this).convert())
