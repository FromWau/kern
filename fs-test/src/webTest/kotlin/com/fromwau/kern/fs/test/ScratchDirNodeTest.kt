package com.fromwau.kern.fs.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.Path

class ScratchDirNodeTest {
    @Test
    fun `without TMPDIR the scratch folders go under the folder os tmpdir names`() {
        assertEquals(Path(nodeTmpdir()), tempRoot(emptyMap<String, String>()::get))
    }
}

private fun nodeTmpdir(): String = js("process.getBuiltinModule('os').tmpdir()")
