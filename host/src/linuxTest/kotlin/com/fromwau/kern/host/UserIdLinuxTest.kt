package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals
import platform.posix.geteuid

class UserIdLinuxTest {
    @Test
    fun `the uid is the effective one the system reports`() = assertEquals(geteuid().toLong(), effectiveUserId)
}
