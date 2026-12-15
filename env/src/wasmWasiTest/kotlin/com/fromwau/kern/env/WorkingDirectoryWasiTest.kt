package com.fromwau.kern.env

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryWasiTest {
    @Test
    fun `WASI reads relative paths from the root as wasi-libc does`() {
        assertEquals(Ok(Path("/")), workingDirectory())
    }
}
