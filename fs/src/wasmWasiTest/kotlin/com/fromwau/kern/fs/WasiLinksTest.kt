package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class WasiLinksTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** wasmtime (cap-std) refuses a symlink whose target starts with `/`. */
    @Test
    fun `a symlink to an absolute target answers Denied`() {
        val link = dir / "link"
        val error = assertIs<FileError.WriteFailed>(link.createSymlink(Path("/tmp")).errorOrNull())
        assertEquals(SystemCause.Denied, error.cause)
    }

    @Test
    fun `a symlink to a target starting with dot dot is made`() {
        createDirectoriesRaw(dir / "sub")
        val link = dir / "sub" / "link"

        link.createSymlink(Path("../a.txt")).assertSuccess()

        assertEquals(OsString("../a.txt"), readLinkTarget(link))
    }

    @Test
    fun `a link is made in the folder it is named in`() {
        assertEquals(LinkPlace(OsString("sub/deeper"), OsString("link")), linkPlace(OsString("sub/deeper/link")))
        assertEquals(LinkPlace(OsString("sub"), OsString("link/")), linkPlace(OsString("sub//link/")))
    }

    @Test
    fun `a link named in the preopen itself is made there`() {
        assertEquals(LinkPlace(null, OsString("link")), linkPlace(OsString("link")))
        assertEquals(LinkPlace(null, OsString("link/")), linkPlace(OsString("link/")))
    }

    // A byte under PATH_MAX; Windows keeps it twice in UTF-16 in a 16,384-byte reparse buffer after a 20-byte header.
    private val longestLinkTarget: Int
        get() = if (testHostOs == HostOs.Windows) (16_384 - 20) / 4 else hostPathMaxBytes - 1

    @Test
    fun `a link target as long as the host holds reads back whole`() {
        // An Apple host holds at most 1023 bytes, still past the first read's 256.
        val target = "a/".repeat(longestLinkTarget / 2) + "a"
        val link = (dir / "link").symlinkHolding(target)

        assertEquals(OsString(target), readLinkTarget(link))
    }

    @Test
    fun `a link target that does not fit the longest read answers NameTooLong`() {
        val link = (dir / "link").symlinkHolding("a/".repeat(150))

        val failure = assertFailsWith<OsCallFailure> { readLinkWithin(link, maxBytes = 256) }
        assertEquals(SystemCause.NameTooLong, failure.ioCause)
        assertEquals(Errno.ENAMETOOLONG.wasi, failure.errno)
    }

    @Test
    fun `a relative symlink holds its target as written`() {
        val link = (dir / "link").also { it.createSymlink(Path("sub/a.txt")).assertSuccess() }
        assertEquals(OsString("sub/a.txt"), readLinkTarget(link))
    }

    @Test
    fun `a target longer than the first buffer reads whole`() {
        val target = "n".repeat(200) + "/" + "m".repeat(200)
        val link = (dir / "link").symlinkHolding(target)
        assertEquals(OsString(target), readLinkTarget(link))
    }

    @Test
    fun `realPath of the preopen is the preopen`() {
        assertEquals(Ok(Path("/tmp")), Path("/tmp").canonicalPath())
    }

    @Test
    fun `a link inside the preopen resolves to its target`() {
        (dir / "a.txt").writeRaw("x")
        val link = (dir / "link").symlinkHolding("a.txt")
        assertEquals(dir / "a.txt", realPath(link))
    }

    @Test
    fun `a chain of links resolves to its end`() {
        createDirectoriesRaw(dir / "sub" / "inner")
        (dir / "sub" / "inner" / "a.txt").writeRaw("x")
        (dir / "sub" / "second").symlinkHolding("inner/a.txt")
        val first = (dir / "first").symlinkHolding("sub/second")
        assertEquals(dir / "sub" / "inner" / "a.txt", realPath(first))
    }

    @Test
    fun `a link to a folder on the way resolves before the names after it`() {
        createDirectoriesRaw(dir / "sub" / "inner")
        (dir / "sub" / "inner" / "a.txt").writeRaw("x")
        (dir / "link").symlinkHolding("sub/inner")
        assertEquals(dir / "sub" / "inner" / "a.txt", realPath(Path("$dir/link/a.txt")))
        assertEquals(dir / "sub", realPath(Path("$dir/link/..")))
    }

    @Test
    fun `a chain of 40 links resolves`() {
        (dir / "a.txt").writeRaw("x")
        val first = linkChain(40)
        assertEquals(dir / "a.txt", realPath(first))
    }

    @Test
    fun `a chain of 41 links is a Loop`() {
        (dir / "a.txt").writeRaw("x")
        val first = linkChain(41)
        val failure = assertFailsWith<OsCallFailure> { realPath(first) }
        assertEquals(SystemCause.Loop to Errno.ELOOP.wasi, failure.ioCause to failure.errno)
    }

    @Test
    fun `two links naming each other are a Loop`() {
        (dir / "b").symlinkHolding("a")
        val a = (dir / "a").symlinkHolding("b")
        val failure = assertFailsWith<OsCallFailure> { realPath(a) }
        assertEquals(SystemCause.Loop to Errno.ELOOP.wasi, failure.ioCause to failure.errno)
    }

    @Test
    fun `a relative path comes back absolute`() {
        (dir / "a.txt").writeRaw("x")
        assertEquals(Path("/"), realPath(Path(".")))
        val relative = Path("tmp/${dir.parentOrNull()?.nameOrEmpty()}/${dir.nameOrEmpty()}/a.txt")

        assertEquals(dir / "a.txt", realPath(relative))
    }

    @Test
    fun `a missing name is NotFound`() {
        val failure = assertFailsWith<OsCallFailure> { realPath(dir / "missing" / "a.txt") }
        assertEquals(SystemCause.NotFound, failure.ioCause)
    }

    // link0 -> link1 -> ... -> link(count - 1) -> a.txt, so following link0 takes count links.
    private fun linkChain(count: Int): Path {
        for (index in 0 until count) {
            val next = if (index == count - 1) "a.txt" else "link${index + 1}"
            (dir / "link$index").symlinkHolding(next)
        }
        return dir / "link0"
    }
}
