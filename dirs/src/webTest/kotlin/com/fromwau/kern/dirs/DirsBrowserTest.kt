package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertNull

class DirsBrowserTest {
    @Test
    fun `a browser has no account home and no folders`() {
        assertNull(platformAccountHome())
        assertNull(folderStatusOrNull(Path("/")))
    }
}
