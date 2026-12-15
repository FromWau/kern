package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertNull

class DirsWasiTest {
    @Test
    fun `WASI has no account home apart from HOME`() {
        assertNull(BaseDirs.accountHome())
    }

    @Test
    fun `WASI reads no folder's owner or mode, so no folder is private`() {
        assertNull(folderStatusOrNull(Path("/tmp")))
    }
}
