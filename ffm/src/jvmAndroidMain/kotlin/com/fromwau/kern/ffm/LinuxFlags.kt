package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi

// What only Linux has: macOS either lacks it or gives its number to something else. The same on x86_64 and ARM.

/** `O_PATH`: an `open` that only finds the file, whatever its permissions. macOS reads the number as `O_SYMLINK`. */
@InternalKernApi
public const val LINUX_O_PATH: Int = 0x200000

/** `MSG_CMSG_CLOEXEC`: `recvmsg` closes the descriptors it receives on exec. */
@InternalKernApi
public const val LINUX_MSG_CMSG_CLOEXEC: Int = 0x40000000

/**
 * The flags a new descriptor gets, which `SOCK_*`, `EFD_*`, `EPOLL_CLOEXEC` and inotify's `IN_*` share with
 * `O_NONBLOCK` and `O_CLOEXEC`.
 */
@InternalKernApi
public enum class DescriptorFlag(public val bit: Int) {
    NONBLOCK(0x800),
    CLOEXEC(0x80000),
}

/** The `MFD_*` flags of `memfd_create`. */
@InternalKernApi
public enum class MemfdFlag(public val bit: Int) {
    CLOEXEC(1),
    ALLOW_SEALING(2),
    EXEC(0x10),
}

/** `F_ADD_SEALS`, the `fcntl` command that puts [Seal]s on a memfd. */
@InternalKernApi
public const val LINUX_F_ADD_SEALS: Int = 1033

/** The `F_SEAL_*` seals [LINUX_F_ADD_SEALS] puts on a memfd. */
@InternalKernApi
public enum class Seal(public val bit: Int) {
    SEAL(1),
    SHRINK(2),
    GROW(4),
    WRITE(8),
}

/** The `SOCK_*` socket types kern makes on Linux. macOS has no `SEQPACKET` for a Unix socket. */
@InternalKernApi
public enum class SocketType(public val code: Int) {
    STREAM(1),
    SEQPACKET(5),
}
