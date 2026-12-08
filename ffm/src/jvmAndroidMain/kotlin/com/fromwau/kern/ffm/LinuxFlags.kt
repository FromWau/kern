package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi

// Linux's own numbers, the same on x86_64 and ARM, unlike OpenFlag's last two.

/**
 * The flags a new descriptor gets, which `SOCK_*`, `EFD_*`, `EPOLL_CLOEXEC` and inotify's `IN_*` share with
 * `O_NONBLOCK` and `O_CLOEXEC`.
 */
@InternalKernApi
public enum class DescriptorFlag(public val bit: Int) {
    NONBLOCK(0x800),
    CLOEXEC(0x80000),
}

/** The `MSG_*` flags of `recvmsg` and `sendmsg`, and those `recvmsg` sets in `msg_flags`. */
@InternalKernApi
public enum class MessageFlag(public val bit: Int) {
    DONTWAIT(0x40),
    NOSIGNAL(0x4000),
    CMSG_CLOEXEC(0x40000000),

    /** Set by `recvmsg` where the message was longer than the buffer it was read into. */
    TRUNC(0x20),

    /** Set by `recvmsg` where control data, descriptors the system closed among it, was discarded. */
    CTRUNC(0x8),
}

/** The `fcntl` commands kern gives, by their `F_*` names. */
@InternalKernApi
public enum class FcntlCommand(public val code: Int) {
    GETFL(3),
    SETFL(4),

    /** A copy of the descriptor, closed on exec, numbered as low as is free from the argument up. */
    DUPFD_CLOEXEC(1030),
    ADD_SEALS(1033),
}

/** `AT_FDCWD`, the folder descriptor that makes an `*at` call take its name as a path. */
@InternalKernApi
public const val AT_FDCWD: Int = -100

/** `AF_UNIX`, the family of a Unix domain socket. */
@InternalKernApi
public const val AF_UNIX: Int = 1

/** `POLLIN` in a `struct pollfd`'s events: there is data to read. */
@InternalKernApi
public const val POLLIN: Short = 1
