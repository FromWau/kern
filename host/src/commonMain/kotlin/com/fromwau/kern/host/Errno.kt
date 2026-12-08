package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * The error numbers kern tells apart, each with the [cause] it stands for and its value on Linux, which is the same on
 * every CPU Linux and Android run on. Other systems number them their own way, as [valueHere] answers.
 */
@InternalKernApi
public enum class Errno(
    public val cause: SystemCause,
    public val linux: Int,
) {
    EPERM(SystemCause.Denied, 1),
    ENOENT(SystemCause.NotFound, 2),
    ESRCH(SystemCause.Other, 3),
    EINTR(SystemCause.Interrupted, 4),
    EIO(SystemCause.InputOutput, 5),
    ENXIO(SystemCause.Other, 6),
    E2BIG(SystemCause.ArgumentListTooLong, 7),
    ENOEXEC(SystemCause.NotExecutable, 8),
    EBADF(SystemCause.BadDescriptor, 9),
    ECHILD(SystemCause.NoChild, 10),
    EAGAIN(SystemCause.WouldBlock, 11),
    ENOMEM(SystemCause.NoResources, 12),
    EACCES(SystemCause.Denied, 13),
    EBUSY(SystemCause.Busy, 16),
    EEXIST(SystemCause.AlreadyExists, 17),

    /** A folder on the way is a file: the path cannot resolve, so nothing is there. */
    ENOTDIR(SystemCause.NotFound, 20),
    EINVAL(SystemCause.InvalidInput, 22),
    ENFILE(SystemCause.TooManyOpenFiles, 23),
    EMFILE(SystemCause.TooManyOpenFiles, 24),
    ETXTBSY(SystemCause.ExecutableFileBusy, 26),
    EFBIG(SystemCause.FileTooLarge, 27),
    ENOSPC(SystemCause.NoSpace, 28),
    EROFS(SystemCause.ReadOnly, 30),
    EPIPE(SystemCause.Other, 32),
    ENAMETOOLONG(SystemCause.NameTooLong, 36),
    ELOOP(SystemCause.Loop, 40),
    EADDRINUSE(SystemCause.Other, 98),
    ECONNRESET(SystemCause.Other, 104),
    ENOBUFS(SystemCause.NoResources, 105),
    ECONNREFUSED(SystemCause.Other, 111),
    EDQUOT(SystemCause.NoSpace, 122),
    ;

    public companion object {
        /** The error Linux numbers [number], or null for one kern does not tell apart. */
        public fun fromLinuxOrNull(number: Int): Errno? = entries.firstOrNull { it.linux == number }
    }
}

/** This error's number on this platform, or null where the platform has none. */
@InternalKernApi
public expect fun Errno.valueHere(): Int?
