package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

// WASI preview1 numbers errno by its own enum, in the order wasi_snapshot_preview1's typenames.witx lists it.
@InternalKernApi
public actual fun Errno.valueHere(): Int? = when (this) {
    Errno.EPERM -> 63
    Errno.ENOENT -> 44
    Errno.ESRCH -> 71
    Errno.EINTR -> 27
    Errno.EIO -> 29
    Errno.ENXIO -> 60
    Errno.E2BIG -> 1
    Errno.ENOEXEC -> 45
    Errno.EBADF -> 8
    Errno.ECHILD -> 12
    Errno.EAGAIN -> 6
    Errno.ENOMEM -> 48
    Errno.EACCES -> 2
    Errno.EEXIST -> 20
    Errno.ENOTDIR -> 54
    Errno.EINVAL -> 28
    Errno.ENFILE -> 41
    Errno.EMFILE -> 33
    Errno.ETXTBSY -> 74
    Errno.EFBIG -> 22
    Errno.ENOSPC -> 51
    Errno.EROFS -> 69
    Errno.ELOOP -> 32
    Errno.ENOBUFS -> 42
    Errno.EDQUOT -> 19
    Errno.EPIPE -> 64
    Errno.EBUSY -> 10
    Errno.ENAMETOOLONG -> 37
    Errno.EADDRINUSE -> 3
    Errno.ECONNRESET -> 15
    Errno.ECONNREFUSED -> 14
}
