package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class ErrnoJvmTest {
    @Test
    fun `a JVM numbers an errno as the system it runs on does`() = assertEquals(
        listOf(11 to 40, 35 to 62),
        listOf(HostOs.Linux, HostOs.Apple.MacOs).map { os -> Errno.EAGAIN.valueOn(os) to Errno.ELOOP.valueOn(os) },
    )
}
