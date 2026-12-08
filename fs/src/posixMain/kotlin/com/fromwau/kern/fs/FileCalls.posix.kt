@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.pointed
import kotlinx.cinterop.toKString
import kotlinx.io.files.Path
import platform.posix.DIR
import platform.posix.closedir
import platform.posix.dirent
import platform.posix.errno
import platform.posix.opendir
import platform.posix.readdir
import platform.posix.set_posix_errno

internal actual val fileCalls: FileCalls = PosixFileCalls()

/** kotlinx-io's calls, but a folder listed by kern's own [readNames], which tells a failed read from the end. */
internal class PosixFileCalls(
    private val read: (CPointer<DIR>) -> CPointer<dirent>? = ::readdir,
) : FileCalls by KotlinxFileCalls {
    override fun list(folder: Path): Collection<Path> {
        val stream = opendir(folder.toString()) ?: throw errnoFailure(about = folder)
        try {
            return readNames(stream, folder, read).map { Path(folder, it) }
        } finally {
            closedir(stream)
        }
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
): List<String> {
    val names = mutableListOf<String>()
    while (true) {
        // readdir answers null both at the end and on a failure, which only errno tells apart.
        set_posix_errno(0)
        val entry = read(stream)
        if (entry == null) {
            if (errno != 0) throw errnoFailure(about)
            return names
        }
        val name = entry.pointed.d_name.toKString()
        if (name != "." && name != "..") names += name
    }
}
