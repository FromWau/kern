package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A walk below `/System/Volumes/Data`, where macOS keeps what its firmlinks show at `/Users` and `/private`. */
class WalkFirmlinksPosixTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a link to the path a firmlink shows stays inside a root on the data volume`() {
        createDirectoriesRaw(dir / "root" / "a")
        val real = (dir / "root").realPath().assertSuccess()
        val root = Path("/System/Volumes/Data$real")
        if (hostOs != HostOs.Apple.MacOs || !root.exists()) return println("skipped: no macOS data volume holds $real")
        createLink(real / "z", real / "a")?.let { throw it }

        val last = root.walkTopDown(Symlinks.Inside).assertSuccess().last().assertSuccess()

        assertEquals(WalkEntry.Skipped(root / "z", Path("z"), WalkSkip.AlreadyEntered(Path("a"))), last)
    }
}
