package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * The error numbers kern tells apart, each with the [cause] it stands for and its value on Linux, on Apple's
 * systems and in WASI preview1. Linux numbers them the same on every CPU Linux and Android run on, and Apple on each of
 * its systems. Neither has a number for a WASI-only one.
 * WASI preview1 numbers them by their place in the `errno` enum of wasi_snapshot_preview1's `typenames.witx`. Other
 * systems number them their own way, as [valueHere] answers.
 */
@InternalKernApi
public enum class Errno(
    public val cause: SystemCause,
    public val linux: Int?,
    public val apple: Int?,
    public val wasi: Int,
) {
    EPERM(SystemCause.Denied, 1, 1, 63),
    ENOENT(SystemCause.NotFound, 2, 2, 44),
    ESRCH(SystemCause.Other, 3, 3, 71),
    EINTR(SystemCause.Interrupted, 4, 4, 27),
    EIO(SystemCause.InputOutput, 5, 5, 29),
    ENXIO(SystemCause.Other, 6, 6, 60),
    E2BIG(SystemCause.ArgumentListTooLong, 7, 7, 1),
    ENOEXEC(SystemCause.NotExecutable, 8, 8, 45),
    EBADF(SystemCause.BadDescriptor, 9, 9, 8),
    ECHILD(SystemCause.NoChild, 10, 10, 12),
    EAGAIN(SystemCause.WouldBlock, 11, 35, 6),
    ENOMEM(SystemCause.NoResources, 12, 12, 48),
    EACCES(SystemCause.Denied, 13, 13, 2),
    EBUSY(SystemCause.Busy, 16, 16, 10),
    EEXIST(SystemCause.AlreadyExists, 17, 17, 20),
    EXDEV(SystemCause.Other, 18, 18, 75),

    /** A folder on the way is a file: the path cannot resolve, so nothing is there. */
    ENOTDIR(SystemCause.NotFound, 20, 20, 54),
    EISDIR(SystemCause.IsADirectory, 21, 21, 31),
    EINVAL(SystemCause.InvalidInput, 22, 22, 28),
    ENFILE(SystemCause.TooManyOpenFiles, 23, 23, 41),
    EMFILE(SystemCause.TooManyOpenFiles, 24, 24, 33),
    ETXTBSY(SystemCause.ExecutableFileBusy, 26, 26, 74),
    EFBIG(SystemCause.FileTooLarge, 27, 27, 22),
    ENOSPC(SystemCause.NoSpace, 28, 28, 51),
    EROFS(SystemCause.ReadOnly, 30, 30, 69),
    EMLINK(SystemCause.Other, 31, 31, 34),
    EPIPE(SystemCause.Other, 32, 32, 64),
    ENAMETOOLONG(SystemCause.NameTooLong, 36, 63, 37),
    ENOSYS(SystemCause.Unsupported, 38, 78, 52),
    ELOOP(SystemCause.Loop, 40, 62, 32),

    /** A name is not valid in the file system's encoding, as a name that is not UTF-8 on APFS and wasmtime. */
    EILSEQ(SystemCause.InvalidInput, 84, 92, 25),

    /** Linux numbers `EOPNOTSUPP` the same; Apple and mingw number it apart, so there it is [SystemCause.Other]. */
    ENOTSUP(SystemCause.Unsupported, 95, 45, 58),
    EADDRINUSE(SystemCause.Other, 98, 48, 3),
    ECONNRESET(SystemCause.Other, 104, 54, 15),
    ENOBUFS(SystemCause.NoResources, 105, 55, 42),
    ECONNREFUSED(SystemCause.Other, 111, 61, 14),
    EDQUOT(SystemCause.NoSpace, 122, 69, 19),

    /** A WASI host refuses a path or right outside what it granted, such as a path leaving a pre-opened folder. */
    ENOTCAPABLE(SystemCause.Denied, linux = null, apple = null, wasi = 76),
    ;

    public companion object {
        /** The error Linux numbers [number], or null for one kern does not tell apart. */
        public fun fromLinuxOrNull(number: Int): Errno? = entries.firstOrNull { it.linux == number }

        /** The error this platform numbers [number], or null for one kern does not tell apart. */
        public fun hereOrNull(number: Int): Errno? = entries.firstOrNull { it.valueHere() == number }

        /** The error named [name], such as Node's `ENOSPC` in an error's `code`, or null for one kern does not name. */
        public fun namedOrNull(name: String): Errno? = entries.firstOrNull { it.name == name }
    }
}

/** This error's number on this platform, or null where the platform has none. */
@InternalKernApi
public expect fun Errno.valueHere(): Int?
