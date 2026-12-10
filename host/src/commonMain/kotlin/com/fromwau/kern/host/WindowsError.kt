package com.fromwau.kern.host

/**
 * The Win32 errors kern types, each with its code and the cause it stands for, as the `errno` names in [Errno] do.
 * Sharing and lock violations, a folder that is not empty and a name too long or malformed stay [SystemCause.Other], as
 * their `errno` counterparts do.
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
    ERROR_FILE_EXISTS(80u, SystemCause.AlreadyExists),
    ERROR_ALREADY_EXISTS(183u, SystemCause.AlreadyExists),
    ERROR_WRITE_PROTECT(19u, SystemCause.ReadOnly),
    ERROR_HANDLE_DISK_FULL(39u, SystemCause.NoSpace),
    ERROR_DISK_FULL(112u, SystemCause.NoSpace),
    ERROR_DISK_QUOTA_EXCEEDED(1295u, SystemCause.NoSpace),
    ERROR_CANT_RESOLVE_FILENAME(1921u, SystemCause.Loop),
}
