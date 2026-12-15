package com.fromwau.kern.fs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.hostFlavour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PathNamesTest {

    @Test
    fun `the entry a path names folds a trailing dot and dot dot by name`() {
        assertEquals(Path("/a"), Path("/a/b/..").namedEntry())
        assertEquals(Path("/a"), Path("/a/b/c/./../..").namedEntry())
        assertEquals(Path("/a/b"), Path("/a/b/.").namedEntry())
        assertEquals(Path("/a/../b"), Path("/a/../b").namedEntry())
        assertEquals(Path("/"), Path("/a/../..").namedEntry())
        assertEquals(Path("."), Path("a/..").namedEntry())
        assertEquals(Path("."), Path(".").namedEntry())
        assertEquals(Path(".."), Path("..").namedEntry())
        assertEquals(Path("..", ".."), Path("a/../../..").namedEntry())
    }

    @Test
    fun `expandTilde replaces a lone tilde with home`() {
        assertEquals(Path("/home/me"), Path("~").expandTilde(Path("/home/me")))
    }

    @Test
    fun `expandTilde expands a tilde before a separator`() {
        assertEquals(Path("/home/me/music"), Path("~/music").expandTilde(Path("/home/me")))
    }

    @Test
    fun `expandTilde leaves a named user tilde path alone`() {
        assertEquals(Path("~bob/x"), Path("~bob/x").expandTilde(Path("/home/me")))
    }

    @Test
    fun `expandTilde leaves an absolute path alone`() {
        assertEquals(Path("/etc/app.toml"), Path("/etc/app.toml").expandTilde(Path("/home/me")))
    }

    // kern hands out paths with `/`, while a caller may spell the same path with `\`.
    @Test
    fun `on Windows a backslash compares as a slash and elsewhere it is part of a name`() {
        val backslashed = Path("C:\\Users\\me\\a")
        val base = Path("C:/Users/me")

        val compared = listOf(backslashed.relativeToOrNull(base), backslashed.startsWith(base))

        assertEquals(if (hostFlavour == Flavour.Windows) listOf(Path("a"), true) else listOf(null, false), compared)
    }

    @Test
    fun `a rest below a base reads dot segments by components`() {
        assertNull(Path("/a/../b").relativeToOrNull(Path("/b")))
        assertEquals(Path("b"), Path("/a/./b").relativeToOrNull(Path("/a")))
    }

    @Test
    fun `a dot base leads only a path spelled from the dot`() {
        assertNull(Path("a").relativeToOrNull(Path(".")))
        assertEquals(Path("a"), Path("./a").relativeToOrNull(Path(".")))
    }
}
