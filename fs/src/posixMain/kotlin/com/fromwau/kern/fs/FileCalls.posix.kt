@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.pointed
import kotlinx.cinterop.readBytes
import platform.posix.DIR
import platform.posix.closedir
import platform.posix.dirent
import platform.posix.errno
import platform.posix.readdir
import platform.posix.set_posix_errno
import platform.posix.strlen

internal actual val fileCalls: FileCalls = PosixFileCalls { NativeCalls }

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
