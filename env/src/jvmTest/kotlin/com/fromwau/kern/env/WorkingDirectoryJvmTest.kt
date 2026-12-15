package com.fromwau.kern.env

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryJvmTest {
    @Test
    fun `the working directory is the one the JVM started in`() {
        assertEquals(Ok(Path(System.getProperty("user.dir"))), workingDirectory())
    }
}
