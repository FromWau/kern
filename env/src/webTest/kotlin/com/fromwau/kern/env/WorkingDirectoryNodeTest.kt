package com.fromwau.kern.env

import com.fromwau.kern.result.Ok
import kotlinx.io.files.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class WorkingDirectoryNodeTest {
    @Test
    fun `the working directory is the one Node names`() {
        assertEquals(Ok(Path(nodeCwd())), workingDirectory())
    }
}

private fun nodeCwd(): String = js("process.cwd()")
