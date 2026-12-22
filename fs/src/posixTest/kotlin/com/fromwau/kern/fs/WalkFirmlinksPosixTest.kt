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

    @Test
    fun `a link in a root whose folders are past PATH_MAX only without firmlinks stays inside`() {
        val real = dir.realPath().assertSuccess()
        val onData = Path("/System/Volumes/Data$real")
        val here = hostOs == HostOs.Apple.MacOs && onData.exists()
        if (!here) return println("skipped: no macOS data volume holds $real")
        // Named without firmlinks, the root is one byte below the longest path, and `a` in it one past it.
        var left = PATH_MAX_BYTES - 2 - "$onData".length
        var root = real
        while (left > 0) {
            val name = if (left > 200) 150 else left - 1
            root /= "d".repeat(name)
            left -= name + 1
        }
        createDirectoriesRaw(root / "a")
        createLink(root / "z", root / "a")?.let { throw it }

        val last = root.walkTopDown(Symlinks.Inside).assertSuccess().last().assertSuccess()

        assertEquals(WalkEntry.Skipped(root / "z", Path("z"), WalkSkip.AlreadyEntered(Path("a"))), last)
    }
}
