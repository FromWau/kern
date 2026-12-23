package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(InternalKernApi::class)
class SymlinkLoopTest {
    private val dir = newTempDir()
    private val links = TestLinks()

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** A symlink that points at itself. */
    private fun selfLoop(): Path = links.make(dir / "self", Path("self"))

    /** The first of two symlinks that point at each other. */
    private fun twoLinkLoop(): Path {
        links.make(dir / "second", Path("first"))
        return links.make(dir / "first", Path("second"))
    }

    private fun Result<*, FileError>.inaccessibleCause(): SystemCause = assertError<FileError.Inaccessible>().cause

    @Test
    fun `fileType of a symlink loop is Inaccessible for Loop`() {
        assertEquals(SystemCause.Loop, selfLoop().fileType().inaccessibleCause())
        assertEquals(SystemCause.Loop, twoLinkLoop().fileType().inaccessibleCause())
    }

    @Test
    fun `readText of a symlink loop is Inaccessible for Loop`() {
        assertEquals(SystemCause.Loop, selfLoop().readText().inaccessibleCause())
        assertEquals(SystemCause.Loop, twoLinkLoop().readText().inaccessibleCause())
    }

    @Test
    fun `leftovers of a symlink loop are Inaccessible for Loop`() {
        assertEquals(SystemCause.Loop, selfLoop().leftovers().inaccessibleCause())
        assertEquals(SystemCause.Loop, twoLinkLoop().leftovers().inaccessibleCause())
    }

    @Test
    fun `a walk that follows links passes over a symlink pointing at itself as LinkLoop`() {
        val loop = selfLoop()

        for (symlinks in listOf(Symlinks.Anywhere, Symlinks.Inside)) {
            val walked = dir
                .walkTopDown(symlinks)
                .assertSuccess()
                .toList()

            assertEquals(listOf(Ok(WalkEntry.Skipped(loop, Path("self"), WalkSkip.LinkLoop))), walked, "$symlinks")
        }
    }

    @Test
    fun `a walk passes over both links of a two-link loop as LinkLoop`() {
        val _ = twoLinkLoop()

        val skipped = dir
            .walkTopDown(Symlinks.Anywhere)
            .assertSuccess()
            .map { it.assertSuccess() }
            .toList()

        val expected = listOf("first", "second").map { WalkEntry.Skipped(dir / it, Path(it), WalkSkip.LinkLoop) }
        assertEquals(expected, skipped)
    }

    @Test
    fun `a lookup below a symlink loop is Inaccessible for Loop`() {
        assertEquals(SystemCause.Loop, (selfLoop() / "x").fileType().inaccessibleCause())
        assertEquals(SystemCause.Loop, (twoLinkLoop() / "x").fileType().inaccessibleCause())
    }

    @Test
    fun `a symlink leading through a loop is Inaccessible for Loop`() {
        val _ = selfLoop()
        val through = links.make(dir / "through", Path("self/x"))
        val intoItself = links.make(dir / "intoItself", Path("intoItself/x"))

        assertEquals(SystemCause.Loop, through.fileType().inaccessibleCause())
        assertEquals(SystemCause.Loop, intoItself.fileType().inaccessibleCause())
    }

    @Test
    fun `creating a symlink below a symlink loop is WriteFailed for Loop`() {
        val self = (selfLoop() / "link").createSymlink(Path("x")).assertError<FileError.WriteFailed>()
        val two = (twoLinkLoop() / "link").createSymlink(Path("x")).assertError<FileError.WriteFailed>()

        assertEquals(listOf(SystemCause.Loop, SystemCause.Loop), listOf(self.cause, two.cause))
    }

    @Test
    fun `locking a symlink loop is LockFailed for Loop`() {
        if (!locksHere) return println(NO_LOCKS)
        val self = selfLoop().tryLock().assertError<FileError.LockFailed>()
        val two = twoLinkLoop().tryLock().assertError<FileError.LockFailed>()

        assertEquals(listOf(SystemCause.Loop, SystemCause.Loop), listOf(self.cause, two.cause))
    }

    @Test
    fun `locking a symlink loop named with a trailing separator is Inaccessible for Loop`() {
        if (!locksHere) return println(NO_LOCKS)
        val named = Path("${selfLoop()}/")

        assertEquals(SystemCause.Loop, named.tryLock().assertError<FileError.Inaccessible>().cause)
    }

    /** A chain of [count] symlinks, each to the next, the last to a file; answers the first. */
    private fun chainOf(count: Int): Path {
        val file = (dir / "file").writeRaw("x")
        return (count downTo 1).fold(file) { next, n -> links.make(dir / "link$n", Path(next.nameOrEmpty())) }
    }

    @Test
    fun `a chain of as many links as Linux follows ends at its file`() {
        assertEquals(dir / "file", chainOf(40).linkChainEnd())
    }

    @Test
    fun `a chain of one link more than Linux follows counts as going round`() {
        assertEquals(null, chainOf(41).linkChainEnd())
    }

    @Test
    fun `a lookup through as many links as Linux follows does not go round`() {
        assertEquals(false, chainOf(40).linksGoRound())
    }

    @Test
    fun `a lookup through one link more than Linux follows goes round`() {
        assertEquals(true, chainOf(41).linksGoRound())
    }

    @Test
    fun `the links on the way are each spelled from folders that are no links in the order they are followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val real = dir.realPath().assertSuccess()
        (real / "b").also { createDirectoriesRaw(it) }
        (real / "b" / "f").writeRaw("x")
        createDirectoriesRaw(real / "a" / "sub")
        links.make(real / "a" / "sub" / "inner", Path("../../b"))
        links.make(real / "a" / "l", Path("sub/inner"))

        val followed = (real / "a" / "l" / "f").linksOnTheWay()

        assertEquals(listOf(real / "a" / "l", real / "a" / "sub" / "inner"), followed)
    }

    @Test
    fun `a lookup through no link follows none`() {
        assertEquals(emptyList(), (dir / "file").writeRaw("x").linksOnTheWay())
    }
}
