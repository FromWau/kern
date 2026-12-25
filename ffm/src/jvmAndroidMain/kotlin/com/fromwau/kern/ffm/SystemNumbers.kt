package com.fromwau.kern.ffm

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.text.InternalKernApi

// What both Linux and macOS have, by each system's own number. Linux's are the same on x86_64 and ARM, and macOS's on
// Intel and Apple chips.

private fun here(
    linux: Int,
    macos: Int,
): Int = if (hostOs is HostOs.Apple) macos else linux

/** The `MSG_*` flags of `recvmsg` and `sendmsg`, and those `recvmsg` sets in `msg_flags`. */
@InternalKernApi
public enum class MessageFlag(
    public val linux: Int,
    public val macos: Int,
) {
    DONTWAIT(0x40, 0x80),
    NOSIGNAL(0x4000, 0x80000),

    /** Set by `recvmsg` where the message was longer than the buffer it was read into. */
    TRUNC(0x20, 0x10),

    /** Set by `recvmsg` where control data, descriptors the system closed among it, was discarded. */
    CTRUNC(0x8, 0x20),
    ;

    public val bit: Int get() = here(linux, macos)
}

/** The `fcntl` commands kern gives, by their `F_*` names. */
@InternalKernApi
public enum class FcntlCommand(
    public val linux: Int,
    public val macos: Int,
) {
    GETFL(3, 3),
    SETFL(4, 4),

    /** Who holds the lock a `struct flock` asks for. */
    GETLK(5, 7),

    /** One try at the lock a `struct flock` asks for. */
    SETLK(6, 8),

    /** A copy of the descriptor, closed on exec, numbered as low as is free from the argument up. */
    DUPFD_CLOEXEC(1030, 67),
    ;

    public val code: Int get() = here(linux, macos)
}

/** The control messages of `sendmsg` and `recvmsg` kern reads, by their `cmsg_level` and `cmsg_type`. */
@InternalKernApi
public enum class ControlMessage(
    public val linuxLevel: Int,
    public val macosLevel: Int,
    public val type: Int,
) {
    /** `SCM_RIGHTS` at `SOL_SOCKET`: descriptors. */
    RIGHTS(linuxLevel = 1, macosLevel = 0xffff, type = 1),
    ;

    public val level: Int get() = here(linuxLevel, macosLevel)
}

/** `AT_FDCWD`, the folder descriptor that makes an `*at` call take its name as a path. */
@InternalKernApi
public val AT_FDCWD: Int get() = here(linux = -100, macos = -2)

/** `AF_UNIX`, the family of a Unix domain socket. */
@InternalKernApi
public const val AF_UNIX: Int = 1

/** `POLLIN` in a `struct pollfd`'s events: there is data to read. */
@InternalKernApi
public const val POLLIN: Short = 1
