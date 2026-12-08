package com.fromwau.kern.ffm

import kotlin.test.Test
import kotlin.test.assertEquals

// The sizes and offsets glibc's headers give on x86_64 and aarch64, as offsetof and sizeof answer them.
class LayoutsJvmTest {
    @Test
    fun `msghdr lays out as 64-bit Linux does`() = assertEquals(
        listOf(56L, 16L, 24L, 32L, 40L, 48L),
        with(SocketMessage) {
            listOf(MSGHDR.byteSize(), MSG_IOV, MSG_IOVLEN, MSG_CONTROL, MSG_CONTROLLEN, MSG_FLAGS)
        },
    )

    @Test
    fun `iovec lays out as 64-bit Linux does`() = assertEquals(
        listOf(16L, 0L, 8L),
        with(SocketMessage) { listOf(IOVEC.byteSize(), IOV_BASE, IOV_LEN) },
    )

    @Test
    fun `a cmsghdr carrying one descriptor lays out as 64-bit Linux does`() = assertEquals(
        listOf(8L, 12L, 16L, 20L, 24L),
        with(SocketMessage) {
            val fd = Int.SIZE_BYTES.toLong()
            listOf(CMSG_LEVEL, CMSG_TYPE, CMSG_DATA, cmsgLen(fd), cmsgSpace(fd))
        },
    )

    @Test
    fun `pollfd lays out as Linux does`() = assertEquals(
        listOf(8L, 0L, 4L, 6L),
        with(PollFd) { listOf(BYTES, FD, EVENTS, REVENTS) },
    )
}
