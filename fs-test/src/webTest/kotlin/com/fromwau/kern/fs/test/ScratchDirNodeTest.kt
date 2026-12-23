@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs.test

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ScratchDirNodeTest {
    @Test
    fun `without TMPDIR the scratch folders go under the folder os tmpdir names`() {
        assertEquals(Path(nodeTmpdir()), tempRoot(emptyMap<String, OsString>()::get))
    }
}

private fun nodeTmpdir(): String = js("process.getBuiltinModule('os').tmpdir()")
