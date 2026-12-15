package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.canonicalPath
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchedFoldersTest {
    // A root has no folder above it, so it is watched as a folder of its own, whose own changes wake a lookup.
    @Test
    fun `a root is watched as itself and never as the working folder`() {
        val root = Path("/")

        assertEquals(mapOf(root to emptySet()), root.watchedFolders(chain = null))
    }

    @Test
    fun `a bare name is watched in the working folder`() {
        val here = Path(".").canonicalPath().assertSuccess()

        assertEquals(mapOf(here to setOf(OsString("app.toml"))), Path("app.toml").watchedFolders(chain = null))
    }
}
