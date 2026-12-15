package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchedFoldersMingwTest {
    // `C:` is read from that drive's working directory, not this process's, so it has no folder above it to watch.
    @Test
    fun `a bare drive is watched as itself and never as the working folder`() {
        val drive = Path("C:")

        assertEquals(mapOf(drive to emptySet()), drive.watchedFolders(chain = null))
    }
}
