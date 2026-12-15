package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** [resolveReal] over a made-up tree, for the cases Node's WASI cannot make, such as a link to an absolute target. */
class ResolveRealTest {
    private val tree = mapOf(
        "/a" to Entry.Folder,
        "/a/b" to Entry.Folder,
        "/a/f.txt" to Entry.Other,
        "/a/abs" to Entry.Link(OsString("/a/b")),
        "/a/up" to Entry.Link(OsString("../a/f.txt")),
        "/a/slash" to Entry.Link(OsString("f.txt/")),
        "/a/empty" to Entry.Link(OsString("")),
    )

    private fun resolve(path: String): Path = resolveReal(Path(path)) { entryOf(it) }

    private fun entryOf(path: Path): Entry =
        tree[path.toString()] ?: throw wasiFailure(path, Errno.ENOENT.wasi)

    @Test
    fun `an absolute link target is read from the root`() {
        assertEquals(Path("/a/b"), resolve("/a/abs"))
    }

    @Test
    fun `a relative link target is read from the folder of the link`() {
        assertEquals(Path("/a/f.txt"), resolve("/a/up"))
    }

    @Test
    fun `dot dot above the root stays at the root`() {
        assertEquals(Path("/a"), resolve("/../../a/./b/.."))
    }

    @Test
    fun `a relative path is read from the root`() {
        assertEquals(Path("/a/b"), resolve("a/b"))
        assertEquals(Path("/"), resolve("."))
    }

    @Test
    fun `a name below a file is ENOTDIR`() {
        val failure = assertFailsWith<OsCallFailure> { resolve("/a/f.txt/b") }
        assertEquals(Errno.ENOTDIR.wasi, failure.errno)
    }

    @Test
    fun `a link target ending in a slash needs a folder`() {
        val failure = assertFailsWith<OsCallFailure> { resolve("/a/slash") }
        assertEquals(Errno.ENOTDIR.wasi, failure.errno)
    }

    @Test
    fun `an empty link target is ENOENT`() {
        val failure = assertFailsWith<OsCallFailure> { resolve("/a/empty") }
        assertEquals(Errno.ENOENT.wasi, failure.errno)
    }

    @Test
    fun `a missing name is ENOENT`() {
        val failure = assertFailsWith<OsCallFailure> { resolve("/a/missing") }
        assertEquals(Errno.ENOENT.wasi, failure.errno)
    }
}
