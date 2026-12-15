package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AccountHomeJvmTest {
    @Test
    fun `the account home on the JVM is user home`() =
        assertEquals(System.getProperty("user.home")?.let(::Path), BaseDirs.accountHome())
}
