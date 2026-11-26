package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class HostOsLinuxTest {
    @Test
    fun `a Linux build is on Linux`() = assertEquals(HostOs.Linux, hostOs)
}
