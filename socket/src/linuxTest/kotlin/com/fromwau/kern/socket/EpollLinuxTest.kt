package com.fromwau.kern.socket

import platform.linux.EPOLLERR
import platform.linux.EPOLLHUP
import platform.linux.EPOLLIN
import platform.linux.EPOLLONESHOT
import platform.linux.EPOLLOUT
import platform.linux.EPOLLRDHUP
import platform.linux.EPOLL_CTL_ADD
import platform.linux.EPOLL_CTL_DEL
import platform.linux.EPOLL_CTL_MOD
import kotlin.test.Test
import kotlin.test.assertEquals

/** The common epoll table against the values in this target's `<sys/epoll.h>`. */
class EpollLinuxTest {
    @Test
    fun `each epoll flag has the bit the headers give it`() {
        assertEquals(
            listOf(EPOLLIN, EPOLLOUT, EPOLLERR, EPOLLHUP, EPOLLRDHUP, EPOLLONESHOT),
            EpollFlag.entries.map { it.bit.toUInt() },
        )
    }

    @Test
    fun `each epoll_ctl operation has the code the headers give it`() {
        assertEquals(listOf(EPOLL_CTL_ADD, EPOLL_CTL_DEL, EPOLL_CTL_MOD), EpollControl.entries.map { it.code })
    }
}
