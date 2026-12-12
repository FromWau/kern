package com.fromwau.kern.env

import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryWasiTest {
    @Test
    fun `WASI has no working directory`() {
        assertEquals(Err(WorkingDirectoryError.Unsupported), workingDirectory())
    }
}
