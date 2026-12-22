package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** What a lookup's not-found on Node turns into on each host, read here through links made on this one. */
class NodeLookupFailureTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    private fun notFound(path: Path) = OsCallFailure(SystemCause.NotFound, path, "stat ENOENT")

    private fun aboveRoot(): Path {
        val depth = dir.realPath().assertSuccess().components().size
        return links.make(dir / "high", Path(List(depth + 2) { ".." }.joinToString("/")))
    }

    @Test
    fun `on Windows a not-found below links that go round is Loop`() {
        val self = links.make(dir / "self", Path("self"))

        assertEquals(SystemCause.Loop, notFound(self / "x").withLinkFailureOn(HostOs.Windows).ioCause)
    }

    @Test
    fun `on Windows a not-found for a link above the root is LinkAboveRoot`() {
        val high = aboveRoot()

        assertEquals(SystemCause.LinkAboveRoot, notFound(high).withLinkFailureOn(HostOs.Windows).ioCause)
    }

    @Test
    fun `a not-found with no link on the way or off Windows stays as it is`() {
        val missing = notFound(dir / "missing")
        val high = notFound(aboveRoot())

        assertSame(missing, missing.withLinkFailureOn(HostOs.Windows))
        assertSame(high, high.withLinkFailureOn(HostOs.Linux))
        assertSame(high, high.withLinkFailureOn(HostOs.Apple.MacOs))
    }

    @Test
    fun `on Windows a not-found with no link on the way reads no link`() {
        val missing = notFound(dir.realPath().assertSuccess() / "missing")
        var walks = 0

        val answered = missing.withLinkFailureOn(HostOs.Windows) { path ->
            walks++
            path.windowsLinkFailure()
        }

        assertSame(missing, answered)
        assertEquals(0, walks)
    }

    @Test
    fun `on Windows a not-found through a folder link reads the links`() {
        val real = (dir / "real").also { folder -> folder.createDirectories().assertSuccess() }
        val missing = notFound(links.make(dir / "link", real) / "missing")
        var walks = 0

        val answered = missing.withLinkFailureOn(HostOs.Windows) { path ->
            walks++
            path.windowsLinkFailure()
        }

        assertSame(missing, answered)
        assertEquals(1, walks)
    }

    @Test
    fun `on Windows a failure other than not-found stays as it is`() {
        val denied = OsCallFailure(SystemCause.Denied, links.make(dir / "self", Path("self")) / "x", "stat EPERM")

        assertSame(denied, denied.withLinkFailureOn(HostOs.Windows))
    }
}
