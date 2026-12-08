package com.fromwau.kern.ffm

import com.fromwau.kern.text.InternalKernApi
import java.lang.foreign.MemoryLayout
import java.lang.foreign.StructLayout
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.foreign.ValueLayout.JAVA_SHORT

/**
 * `struct msghdr`, `struct iovec` and `struct cmsghdr` of `sendmsg` and `recvmsg`, as every 64-bit Linux CPU lays
 * them out, x86_64 and aarch64 alike.
 */
@InternalKernApi
public object SocketMessage {
    public val MSGHDR: StructLayout = MemoryLayout.structLayout(
        ADDRESS.withName("msg_name"),
        JAVA_INT.withName("msg_namelen"),
        MemoryLayout.paddingLayout(4),
        ADDRESS.withName("msg_iov"),
        JAVA_LONG.withName("msg_iovlen"),
        ADDRESS.withName("msg_control"),
        JAVA_LONG.withName("msg_controllen"),
        JAVA_INT.withName("msg_flags"),
        MemoryLayout.paddingLayout(4),
    )
    public val MSG_IOV: Long = MSGHDR.offsetOf("msg_iov")
    public val MSG_IOVLEN: Long = MSGHDR.offsetOf("msg_iovlen")
    public val MSG_CONTROL: Long = MSGHDR.offsetOf("msg_control")
    public val MSG_CONTROLLEN: Long = MSGHDR.offsetOf("msg_controllen")
    public val MSG_FLAGS: Long = MSGHDR.offsetOf("msg_flags")

    public val IOVEC: StructLayout = MemoryLayout.structLayout(
        ADDRESS.withName("iov_base"),
        JAVA_LONG.withName("iov_len"),
    )
    public val IOV_BASE: Long = IOVEC.offsetOf("iov_base")
    public val IOV_LEN: Long = IOVEC.offsetOf("iov_len")

    public val CMSGHDR: StructLayout = MemoryLayout.structLayout(
        JAVA_LONG.withName("cmsg_len"),
        JAVA_INT.withName("cmsg_level"),
        JAVA_INT.withName("cmsg_type"),
    )
    public val CMSG_LEVEL: Long = CMSGHDR.offsetOf("cmsg_level")
    public val CMSG_TYPE: Long = CMSGHDR.offsetOf("cmsg_type")

    /** `CMSG_DATA`'s offset: the data follows the header, which is already a multiple of its alignment. */
    public val CMSG_DATA: Long = CMSGHDR.byteSize()

    /** `CMSG_LEN`: a control message's `cmsg_len` with [dataBytes] of data. */
    public fun cmsgLen(dataBytes: Long): Long = CMSG_DATA + dataBytes

    /** `CMSG_SPACE`: the room a control message with [dataBytes] of data takes, padded to the header's alignment. */
    public fun cmsgSpace(dataBytes: Long): Long {
        val alignment = CMSGHDR.byteAlignment()
        return CMSG_DATA + (dataBytes + alignment - 1) / alignment * alignment
    }
}

/** `struct pollfd`, the same on every Linux CPU. */
@InternalKernApi
public object PollFd {
    public val LAYOUT: StructLayout = MemoryLayout.structLayout(
        JAVA_INT.withName("fd"),
        JAVA_SHORT.withName("events"),
        JAVA_SHORT.withName("revents"),
    )
    public val BYTES: Long = LAYOUT.byteSize()
    public val FD: Long = LAYOUT.offsetOf("fd")
    public val EVENTS: Long = LAYOUT.offsetOf("events")
    public val REVENTS: Long = LAYOUT.offsetOf("revents")
}

private fun MemoryLayout.offsetOf(name: String): Long = byteOffset(MemoryLayout.PathElement.groupElement(name))
