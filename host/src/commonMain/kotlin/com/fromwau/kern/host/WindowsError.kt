package com.fromwau.kern.host

/**
 * The Win32 errors kern types, each with its code and the cause it stands for, as the `errno` names in [Errno] do and
 * as Rust's `decode_error_kind` in `library/std/src/sys/io/error/windows.rs` maps them. Where Rust's kind has no kern
 * cause, the `errno` counterpart decides: `ERROR_DIRECTORY`, a name on the way that is not a folder, is
 * [SystemCause.NotFound] as `ENOTDIR` is, and `ERROR_FILENAME_EXCED_RANGE`, an invalid file name to Rust, is
 * [SystemCause.NameTooLong] as `ENAMETOOLONG` is. `ERROR_INVALID_REPARSE_DATA`, which a lookup answers for a symlink
 * whose `..`s climb above the root of its drive, is [SystemCause.LinkAboveRoot]. Sharing and lock violations, a folder
 * that is not empty and a malformed name stay [SystemCause.Other]: kern names no cause for them.
 */
internal enum class WindowsError(
    val code: UInt,
    val cause: SystemCause,
) {
    ERROR_ACCESS_DENIED(5u, SystemCause.Denied),
    ERROR_NETWORK_ACCESS_DENIED(65u, SystemCause.Denied),
    ERROR_PRIVILEGE_NOT_HELD(1314u, SystemCause.Denied),
    ERROR_FILE_NOT_FOUND(2u, SystemCause.NotFound),
    ERROR_PATH_NOT_FOUND(3u, SystemCause.NotFound),
    ERROR_INVALID_DRIVE(15u, SystemCause.NotFound),
    ERROR_BAD_NETPATH(53u, SystemCause.NotFound),
    ERROR_BAD_NET_NAME(67u, SystemCause.NotFound),
    ERROR_DIRECTORY(267u, SystemCause.NotFound),
    ERROR_FILE_EXISTS(80u, SystemCause.AlreadyExists),
    ERROR_ALREADY_EXISTS(183u, SystemCause.AlreadyExists),
    ERROR_WRITE_PROTECT(19u, SystemCause.ReadOnly),
    ERROR_HANDLE_DISK_FULL(39u, SystemCause.NoSpace),
    ERROR_DISK_FULL(112u, SystemCause.NoSpace),
    ERROR_DISK_QUOTA_EXCEEDED(1295u, SystemCause.NoSpace),
    ERROR_CANT_RESOLVE_FILENAME(1921u, SystemCause.Loop),
    ERROR_INVALID_REPARSE_DATA(4392u, SystemCause.LinkAboveRoot),
    ERROR_TOO_MANY_OPEN_FILES(4u, SystemCause.TooManyOpenFiles),
    ERROR_NOT_ENOUGH_MEMORY(8u, SystemCause.NoResources),
    ERROR_OUTOFMEMORY(14u, SystemCause.NoResources),
    ERROR_INVALID_PARAMETER(87u, SystemCause.InvalidInput),
    ERROR_NEGATIVE_SEEK(131u, SystemCause.InvalidInput),
    ERROR_FILE_TOO_LARGE(223u, SystemCause.FileTooLarge),
    ERROR_IO_DEVICE(1117u, SystemCause.InputOutput),
    ERROR_BUSY(170u, SystemCause.Busy),
    ERROR_FILENAME_EXCED_RANGE(206u, SystemCause.NameTooLong),
    ERROR_DIRECTORY_NOT_SUPPORTED(336u, SystemCause.IsADirectory),
    ERROR_CALL_NOT_IMPLEMENTED(120u, SystemCause.Unsupported),
}
