@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.EINTR
import platform.posix.errno
import platform.posix.stat

// The calls below act on a name in a folder held open as a descriptor. Each answers as the C call does: 0 or a new
// descriptor, or -1 with errno set. Linux makes them as system calls, since its Kotlin/Native headers declare none.

/**
 * [call] made again for as long as it fails with EINTR, answering what it last answered, as Rust's `cvt_r` does: a
 * signal handler installed without SA_RESTART cuts a waiting call short. Never for `close`, which POSIX leaves the
 * descriptor of unspecified after EINTR and Linux has already closed.
 */
internal inline fun retryingInterrupted(call: () -> Int): Int {
    while (true) {
        val answer = call()
        if (answer != -1 || errno != EINTR) return answer
    }
}

/** What a folder-relative call takes for "from the working directory", so a whole path can stand for a name. */
internal expect val WORKING_DIRECTORY: Int

/** `openat` of [name] in [folder] with [flags], a file it creates getting [mode], made again after EINTR. */
internal expect fun openAt(
    folder: Int,
    name: OsString,
    flags: Int,
    mode: Int,
): Int

/** `faccessat` of [name] in [folder] for [mode], such as `W_OK`, asked as the effective user, a link followed. */
internal expect fun accessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int

/** `faccessat` of [name] in [folder] for [mode], asked as the real user, as `access` asks, a link followed. */
internal expect fun realUserAccessAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int

/** Whether [folder] is on a FUSE file system, or [path] when [folder] is [WORKING_DIRECTORY]. */
internal expect fun isOnFuse(
    folder: Int,
    path: Path,
): Boolean

/** The status of [name] itself in [folder], a link at it never followed, read into [into]. */
internal expect fun statusAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int

/** The status of what [name] in [folder] leads to, every link followed, read into [into]. */
internal expect fun statusThroughAt(
    folder: Int,
    name: OsString,
    into: CPointer<stat>,
): Int

/** `mkdirat` of [name] in [folder] with [mode]. */
internal expect fun makeFolderAt(
    folder: Int,
    name: OsString,
    mode: Int,
): Int

/** `unlinkat` of [name] in [folder]: the empty folder there when [isFolder], otherwise the file or link. */
internal expect fun removeAt(
    folder: Int,
    name: OsString,
    isFolder: Boolean,
): Int

/** `renameat` of [from] in [fromFolder] to [to] in [toFolder], replacing a file or link there. */
internal expect fun renameAt(
    fromFolder: Int,
    from: OsString,
    toFolder: Int,
    to: OsString,
): Int

/** `symlinkat`: makes [name] in [folder] a link holding [target]. */
internal expect fun symlinkAt(
    target: Path,
    folder: Int,
    name: OsString,
): Int

/** `readlinkat` of [name] in [folder] into [buffer] of [size] bytes, answering the length read or -1. */
internal expect fun readLinkAt(
    folder: Int,
    name: OsString,
    buffer: CPointer<ByteVar>,
    size: Int,
): Int

/** `fchownat` of [name] in [folder] to [group], its owner and a link at it left as they are. */
internal expect fun changeGroupAt(
    folder: Int,
    name: OsString,
    group: UInt,
): Int
