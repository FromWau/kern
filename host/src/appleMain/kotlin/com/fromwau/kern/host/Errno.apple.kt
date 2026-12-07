package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.E2BIG as E2BIG_HERE
import platform.posix.EACCES as EACCES_HERE
import platform.posix.EAGAIN as EAGAIN_HERE
import platform.posix.EBADF as EBADF_HERE
import platform.posix.ECHILD as ECHILD_HERE
import platform.posix.EDQUOT as EDQUOT_HERE
import platform.posix.EEXIST as EEXIST_HERE
import platform.posix.EFBIG as EFBIG_HERE
import platform.posix.EINTR as EINTR_HERE
import platform.posix.EINVAL as EINVAL_HERE
import platform.posix.EIO as EIO_HERE
import platform.posix.ENOTDIR as ENOTDIR_HERE
import platform.posix.ENXIO as ENXIO_HERE
import platform.posix.ELOOP as ELOOP_HERE
import platform.posix.EMFILE as EMFILE_HERE
import platform.posix.ENFILE as ENFILE_HERE
import platform.posix.ENOBUFS as ENOBUFS_HERE
import platform.posix.ENOENT as ENOENT_HERE
import platform.posix.ENOMEM as ENOMEM_HERE
import platform.posix.ENOSPC as ENOSPC_HERE
import platform.posix.EPERM as EPERM_HERE
import platform.posix.EROFS as EROFS_HERE
import platform.posix.ETXTBSY as ETXTBSY_HERE

// Darwin numbers several of these its own way, so each is read from its headers.
@OptIn(ExperimentalForeignApi::class)
@InternalKernApi
public actual fun Errno.valueHere(): Int? = when (this) {
    Errno.EPERM -> EPERM_HERE
    Errno.ENOENT -> ENOENT_HERE
    Errno.EINTR -> EINTR_HERE
    Errno.EIO -> EIO_HERE
    Errno.ENXIO -> ENXIO_HERE
    Errno.ENOTDIR -> ENOTDIR_HERE
    Errno.E2BIG -> E2BIG_HERE
    Errno.EBADF -> EBADF_HERE
    Errno.ECHILD -> ECHILD_HERE
    Errno.EAGAIN -> EAGAIN_HERE
    Errno.ENOMEM -> ENOMEM_HERE
    Errno.EACCES -> EACCES_HERE
    Errno.EEXIST -> EEXIST_HERE
    Errno.EINVAL -> EINVAL_HERE
    Errno.ENFILE -> ENFILE_HERE
    Errno.EMFILE -> EMFILE_HERE
    Errno.ETXTBSY -> ETXTBSY_HERE
    Errno.EFBIG -> EFBIG_HERE
    Errno.ENOSPC -> ENOSPC_HERE
    Errno.EROFS -> EROFS_HERE
    Errno.ELOOP -> ELOOP_HERE
    Errno.ENOBUFS -> ENOBUFS_HERE
    Errno.EDQUOT -> EDQUOT_HERE
}
