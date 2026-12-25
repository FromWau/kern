package com.fromwau.kern.dirs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals

class BaseDirsTvosTest {
    @Test
    fun `config and data lie in the Caches folder but apart from the cache`() {
        val dirs = BaseDirsFactory().create().assertSuccess()

        val support = Path(dirs.cacheHome, "Application Support")
        assertEquals(support, dirs.configHome)
        assertEquals(support, dirs.dataHome)
        assertEquals(support, dirs.stateHome)
    }
}
