package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** What kern's own link reading finds for a lookup that Windows fails, read the same on every host. */
class WindowsLinkFailureTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val inner = (dir / "a" / "b").also { createDirectoriesRaw(it) }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** Enough `..`s, joined by `/`, to climb two names above the root from [inner]. */
    private val climb = List(inner.realPath().assertSuccess().components().size + 2) { ".." }.joinToString("/")

    /** A link in [inner] whose target climbs above the root. */
    private fun aboveRoot(): Path = links.make(inner / "high", Path(climb))

    @Test
    fun `a link whose target climbs above the root is LinkAboveRoot as is a name below it`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val high = aboveRoot()

        assertEquals(SystemCause.LinkAboveRoot, high.windowsLinkFailure())
        assertEquals(SystemCause.LinkAboveRoot, (high / "x").windowsLinkFailure())
    }

    @Test
    fun `a link reached through another link whose target climbs above the root is LinkAboveRoot`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val high = aboveRoot()

        assertEquals(SystemCause.LinkAboveRoot, links.make(dir / "via", high).windowsLinkFailure())
    }

    @Test
    fun `links that go round are Loop`() {
        val self = links.make(dir / "self", Path("self"))
        links.make(dir / "second", Path("first"))
        val first = links.make(dir / "first", Path("second"))

        assertEquals(SystemCause.Loop, self.windowsLinkFailure())
        assertEquals(SystemCause.Loop, (self / "x").windowsLinkFailure())
        assertEquals(SystemCause.Loop, (first / "x").windowsLinkFailure())
    }

    @Test
    fun `a link up and down the tree and a missing name and a dot dot in the asked path are no failure`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val up = links.make(inner / "up", Path("../../a/b"))

        assertNull(up.windowsLinkFailure())
        assertNull((up / "missing").windowsLinkFailure())
        assertNull((inner / climb).windowsLinkFailure())
    }

    @Test
    fun `ERROR_INVALID_REPARSE_DATA is what the own link reading finds and Other where it finds nothing`() {
        val self = links.make(dir / "self", Path("self"))

        assertEquals(SystemCause.Loop, windowsCause(ERROR_INVALID_REPARSE_DATA, self))
        assertEquals(SystemCause.Other, windowsCause(ERROR_INVALID_REPARSE_DATA, inner))
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        assertEquals(SystemCause.LinkAboveRoot, windowsCause(ERROR_INVALID_REPARSE_DATA, aboveRoot()))
    }
}

private const val ERROR_INVALID_REPARSE_DATA = 4392u
