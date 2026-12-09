package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UserIdTest {
    @Test
    fun `every Unix names a uid that is not negative and Windows none`() {
        val uid = effectiveUserId
        when (hostOs) {
            HostOs.Windows -> assertNull(uid)
            // A browser and WASI have none.
            HostOs.Other -> assertTrue(uid == null || uid >= 0, "uid $uid")
            else -> assertTrue(uid != null && uid >= 0, "uid $uid")
        }
    }
}
