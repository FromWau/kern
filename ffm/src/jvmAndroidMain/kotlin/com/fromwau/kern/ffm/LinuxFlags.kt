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

/** The `MFD_*` flags of `memfd_create`. */
@InternalKernApi
public enum class MemfdFlag(public val bit: Int) {
    CLOEXEC(1),
    ALLOW_SEALING(2),
    EXEC(0x10),
}

/** The `F_SEAL_*` seals [FcntlCommand.ADD_SEALS] puts on a memfd. */
@InternalKernApi
public enum class Seal(public val bit: Int) {
    SEAL(1),
    SHRINK(2),
    GROW(4),
    WRITE(8),
}

/** The `SOCK_*` socket types kern makes. */
@InternalKernApi
public enum class SocketType(public val code: Int) {
    STREAM(1),
    SEQPACKET(5),
}

/** The control messages of `sendmsg` and `recvmsg` kern reads, by their `cmsg_level` and `cmsg_type`. */
@InternalKernApi
public enum class ControlMessage(public val level: Int, public val type: Int) {
    /** `SCM_RIGHTS` at `SOL_SOCKET`: descriptors. */
    RIGHTS(1, 1),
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
