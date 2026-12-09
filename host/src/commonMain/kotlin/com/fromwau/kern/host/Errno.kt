package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * The error numbers kern tells apart, each with the [cause] it stands for, its value on Linux, which is the same on
 * every CPU Linux and Android run on, and its value in WASI preview1, the place of its name in the `errno` enum of
 * wasi_snapshot_preview1's `typenames.witx`. Other systems number them their own way, as [valueHere] answers.
 */
@InternalKernApi
public enum class Errno(
    public val cause: SystemCause,
    public val linux: Int,
    public val wasi: Int,
) {
    EPERM(SystemCause.Denied, 1, 63),
    ENOENT(SystemCause.NotFound, 2, 44),
    ESRCH(SystemCause.Other, 3, 71),
    EINTR(SystemCause.Interrupted, 4, 27),
    EIO(SystemCause.InputOutput, 5, 29),
    ENXIO(SystemCause.Other, 6, 60),
    E2BIG(SystemCause.ArgumentListTooLong, 7, 1),
    ENOEXEC(SystemCause.NotExecutable, 8, 45),
    EBADF(SystemCause.BadDescriptor, 9, 8),
    ECHILD(SystemCause.NoChild, 10, 12),
    EAGAIN(SystemCause.WouldBlock, 11, 6),
    ENOMEM(SystemCause.NoResources, 12, 48),
    EACCES(SystemCause.Denied, 13, 2),
    EBUSY(SystemCause.Busy, 16, 10),
    EEXIST(SystemCause.AlreadyExists, 17, 20),

    /** A folder on the way is a file: the path cannot resolve, so nothing is there. */
    ENOTDIR(SystemCause.NotFound, 20, 54),
    EINVAL(SystemCause.InvalidInput, 22, 28),
    ENFILE(SystemCause.TooManyOpenFiles, 23, 41),
    EMFILE(SystemCause.TooManyOpenFiles, 24, 33),
    ETXTBSY(SystemCause.ExecutableFileBusy, 26, 74),
    EFBIG(SystemCause.FileTooLarge, 27, 22),
    ENOSPC(SystemCause.NoSpace, 28, 51),
    EROFS(SystemCause.ReadOnly, 30, 69),
    EPIPE(SystemCause.Other, 32, 64),
    ENAMETOOLONG(SystemCause.NameTooLong, 36, 37),
    ELOOP(SystemCause.Loop, 40, 32),
    EADDRINUSE(SystemCause.Other, 98, 3),
    ECONNRESET(SystemCause.Other, 104, 15),
    ENOBUFS(SystemCause.NoResources, 105, 42),
    ECONNREFUSED(SystemCause.Other, 111, 14),
    EDQUOT(SystemCause.NoSpace, 122, 19),
    ;

    public companion object {
        /** The error Linux numbers [number], or null for one kern does not tell apart. */
        public fun fromLinuxOrNull(number: Int): Errno? = entries.firstOrNull { it.linux == number }
    }
}

/** This error's number on this platform, or null where the platform has none. */
@InternalKernApi
public expect fun Errno.valueHere(): Int?
