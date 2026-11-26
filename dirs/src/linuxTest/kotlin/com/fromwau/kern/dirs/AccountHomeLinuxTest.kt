package com.fromwau.kern.dirs

import com.fromwau.kern.test.support.runShell
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AccountHomeLinuxTest {
    @Test
    fun `the account home on Linux is the account database's whatever HOME says`() {
        val listed = runShell("getent passwd \"$(id -u)\" | cut -d: -f6").output.trim()

        assertEquals(Path(listed), BaseDirs.accountHome())
    }
}
