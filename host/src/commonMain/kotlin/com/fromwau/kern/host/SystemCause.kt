package com.fromwau.kern.host

import com.fromwau.kern.text.InternalKernApi

/**
 * Why the system refused a call kern made, read from the error number the call set, as Rust's `io::ErrorKind` names
 * it. Every kern error that reports such a refusal carries one, beside the raw number, so a caller matches the cause
 * with an exhaustive `when` and keeps the number for a log. Each error documents which causes it can carry.
 */
public enum class SystemCause {
    /** This user may not do it: `EACCES`, `EPERM`. */
    Denied,

    /** Nothing is at the path, or a folder on the way is missing or a file: `ENOENT`, `ENOTDIR`. */
    NotFound,

    /** Something is already there: `EEXIST`. */
    AlreadyExists,

    /** The file system is mounted read-only: `EROFS`. */
    ReadOnly,

    /** The disk or this user's quota is full: `ENOSPC`, `EDQUOT`. */
    NoSpace,

    /** Too many symlinks on the way, or a symlink was met where none may be: `ELOOP`. */
    Loop,

    /**
     * A symlink on the way holds a target whose `..`s climb above the root of its drive, which Windows refuses to
     * follow. Windows reports it as `ERROR_INVALID_REPARSE_DATA`, which also stands for a damaged reparse point, so
     * only a failure on a path where kern finds such a link is this cause. Linux and macOS stay at the root instead,
     * so only a Windows host answers it.
     */
    LinkAboveRoot,

    /** This process or the system has as many open files as it may: `EMFILE`, `ENFILE`. */
    TooManyOpenFiles,

    /** The system is short of memory or buffers: `ENOMEM`, `ENOBUFS`. */
    NoResources,

    /** The arguments and environment of a new program are too long: `E2BIG`. */
    ArgumentListTooLong,

    /** The file is not a program the system can run, as a script with no `#!` line: `ENOEXEC`. */
    NotExecutable,

    /** The program file is open for writing: `ETXTBSY`. */
    ExecutableFileBusy,

    /** An argument the call does not accept, usually a bug in the caller: `EINVAL`. */
    InvalidInput,

    /** A signal cut the call short: `EINTR`. */
    Interrupted,

    /** The call would have to wait, and was asked not to: `EAGAIN`. */
    WouldBlock,

    /** The descriptor is not open, or not open for this: `EBADF`. */
    BadDescriptor,

    /** The file would grow past the size the system or the process allows: `EFBIG`. */
    FileTooLarge,

    /** The device failed to read or write: `EIO`. */
    InputOutput,

    /** There is no such child to wait for: `ECHILD`. */
    NoChild,

    /** A write took none of the bytes, with no error number to say why. */
    WriteZero,

    /** The resource is in use, such as a mount point a rename would replace: `EBUSY`. */
    Busy,

    /** A name, or the whole path, is longer than the file system or the system allows: `ENAMETOOLONG`. */
    NameTooLong,

    /** The path is a folder where the call needs a file, as opening a folder for writing: `EISDIR`. */
    IsADirectory,

    /** The system, its file system or the call does not support what was asked: `ENOSYS`, `ENOTSUP`. */
    Unsupported,

    /** A refusal kern names no cause for; the raw number beside it says which. */
    Other,

    ;

    public companion object {
        /** The cause the error number [errno], as this platform numbers it, stands for. */
        public fun ofErrno(errno: Int): SystemCause =
            Errno.hereOrNull(errno)?.cause ?: Other

        /**
         * [ofErrno] for a call that starts a process or thread, as `fork`, `posix_spawn` and `pthread_create`, whose
         * `EAGAIN` means a limit on processes or threads was reached: [NoResources], not [WouldBlock].
         */
        public fun ofStartErrno(errno: Int): SystemCause =
            if (Errno.EAGAIN.valueHere() == errno) NoResources else ofErrno(errno)

        /** The cause the error name [name] stands for, such as Node's `ENOSPC` in an error's `code`. */
        public fun ofErrnoName(name: String): SystemCause =
            Errno.namedOrNull(name)?.cause ?: Other

        /** The cause the Win32 error [code], as `GetLastError` answers it, stands for. */
        @InternalKernApi
        public fun ofWindowsError(code: UInt): SystemCause =
            WindowsError.entries.firstOrNull { it.code == code }?.cause ?: Other
    }
}
