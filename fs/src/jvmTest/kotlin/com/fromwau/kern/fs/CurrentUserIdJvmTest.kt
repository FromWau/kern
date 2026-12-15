package com.fromwau.kern.fs

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class CurrentUserIdJvmTest {
    @Test
    fun `the uid is the owner of a file this process makes`() {
        val fresh = Files.createTempFile("kern-uid-test", null)
        val owner = try {
            Files.getAttribute(fresh, "unix:uid") as Int
        } finally {
            Files.delete(fresh)
        }

        assertEquals(owner.toUInt().toLong(), currentUserId())
    }
}
