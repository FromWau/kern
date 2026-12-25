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
import platform.posix.close
import platform.posix.closedir
import platform.posix.dirent
import platform.posix.errno
import platform.posix.fdopendir
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.remove
import platform.posix.rename
import platform.posix.set_posix_errno
import platform.posix.strlen

internal actual val fileCalls: FileCalls = PosixFileCalls()

/** The C library's calls, a folder listed by [namesThenClosed], which tells a failed read from the end. */
internal class PosixFileCalls(
    private val read: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
) : FileCalls {
    override fun source(path: Path): RawSource = openFileSource(path)

    override fun list(folder: Path): Collection<Path> {
        var stream: CPointer<DIR>? = null
        val opened = reaching(
            folder,
            followLast = true,
            direct = {
                stream = memScoped { opendir(cPath(folder)) }
                if (stream == null) -1 else 0
            },
            held = { parent, name ->
                val descriptor = openAt(parent, name, READABLE_OPEN, 0)
                if (descriptor >= 0) stream = folderStreamOf(descriptor, about = folder)
                if (descriptor < 0) -1 else 0
            },
        )
        if (opened != 0) throw errnoFailure(about = folder)
        return checkNotNull(stream).namesThenClosed(read).orThrow(NativeCalls, about = folder).map { folder / it }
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

/** A stream over the folder open as [descriptor], which it takes over, closing it also when it fails. */
internal fun folderStreamOf(
    descriptor: Int,
    about: Path,
): CPointer<DIR> = fdopendir(descriptor) ?: run {
    val failure = errnoFailure(about = about)
    close(descriptor)
    throw failure
}

/** The names this stream reads, `.` and `..` left out, each read by [read]; the stream is closed after. */
internal fun CPointer<DIR>.namesThenClosed(
    read: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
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
