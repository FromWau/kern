package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.E2BIG as E2BIG_HERE
import platform.posix.EACCES as EACCES_HERE
import platform.posix.EADDRINUSE as EADDRINUSE_HERE
import platform.posix.EAGAIN as EAGAIN_HERE
import platform.posix.EBADF as EBADF_HERE
import platform.posix.ECHILD as ECHILD_HERE
import platform.posix.ECONNREFUSED as ECONNREFUSED_HERE
import platform.posix.ECONNRESET as ECONNRESET_HERE
import platform.posix.EBUSY as EBUSY_HERE
import platform.posix.EDQUOT as EDQUOT_HERE
import platform.posix.EEXIST as EEXIST_HERE
import platform.posix.EFBIG as EFBIG_HERE
import platform.posix.EILSEQ as EILSEQ_HERE
import platform.posix.EINTR as EINTR_HERE
import platform.posix.EINVAL as EINVAL_HERE
import platform.posix.EIO as EIO_HERE
import platform.posix.EISDIR as EISDIR_HERE
import platform.posix.ELOOP as ELOOP_HERE
import platform.posix.EMFILE as EMFILE_HERE
import platform.posix.EMLINK as EMLINK_HERE
import platform.posix.ENAMETOOLONG as ENAMETOOLONG_HERE
import platform.posix.ENFILE as ENFILE_HERE
import platform.posix.ENOBUFS as ENOBUFS_HERE
import platform.posix.ENOENT as ENOENT_HERE
import platform.posix.ENOEXEC as ENOEXEC_HERE
import platform.posix.ENOMEM as ENOMEM_HERE
import platform.posix.ENOSPC as ENOSPC_HERE
import platform.posix.ENOSYS as ENOSYS_HERE
import platform.posix.ENOTDIR as ENOTDIR_HERE
import platform.posix.ENOTSUP as ENOTSUP_HERE
import platform.posix.ENXIO as ENXIO_HERE
import platform.posix.EPERM as EPERM_HERE
import platform.posix.EPIPE as EPIPE_HERE
import platform.posix.EROFS as EROFS_HERE
import platform.posix.ESRCH as ESRCH_HERE
import platform.posix.ETXTBSY as ETXTBSY_HERE
import platform.posix.EXDEV as EXDEV_HERE

// Darwin numbers several of these its own way, so each is read from its headers.
@OptIn(ExperimentalForeignApi::class)
@InternalKernApi
public actual fun Errno.valueHere(): Int? = when (this) {
    Errno.EPERM -> EPERM_HERE
    Errno.ENOENT -> ENOENT_HERE
    Errno.ESRCH -> ESRCH_HERE
    Errno.EINTR -> EINTR_HERE
    Errno.EIO -> EIO_HERE
    Errno.ENXIO -> ENXIO_HERE
    Errno.ENOTDIR -> ENOTDIR_HERE
    Errno.EISDIR -> EISDIR_HERE
    Errno.E2BIG -> E2BIG_HERE
    Errno.ENOEXEC -> ENOEXEC_HERE
    Errno.EBADF -> EBADF_HERE
    Errno.ECHILD -> ECHILD_HERE
    Errno.EAGAIN -> EAGAIN_HERE
    Errno.ENOMEM -> ENOMEM_HERE
    Errno.EACCES -> EACCES_HERE
    Errno.EEXIST -> EEXIST_HERE
    Errno.EXDEV -> EXDEV_HERE
    Errno.EINVAL -> EINVAL_HERE
    Errno.ENFILE -> ENFILE_HERE
    Errno.EMFILE -> EMFILE_HERE
    Errno.ETXTBSY -> ETXTBSY_HERE
    Errno.EFBIG -> EFBIG_HERE
    Errno.ENOSPC -> ENOSPC_HERE
    Errno.EROFS -> EROFS_HERE
    Errno.EMLINK -> EMLINK_HERE
    Errno.EPIPE -> EPIPE_HERE
    Errno.EBUSY -> EBUSY_HERE
    Errno.ENAMETOOLONG -> ENAMETOOLONG_HERE
    Errno.ENOSYS -> ENOSYS_HERE
    Errno.ENOTSUP -> ENOTSUP_HERE
    Errno.EADDRINUSE -> EADDRINUSE_HERE
    Errno.ECONNRESET -> ECONNRESET_HERE
    Errno.ECONNREFUSED -> ECONNREFUSED_HERE
    Errno.ELOOP -> ELOOP_HERE
    Errno.EILSEQ -> EILSEQ_HERE
    Errno.ENOBUFS -> ENOBUFS_HERE
    Errno.EDQUOT -> EDQUOT_HERE
    Errno.ENOTCAPABLE -> null
}
