@file:OptIn(ExperimentalAtomicApi::class, ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.map
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Lookups, listings and reads that follow each link themselves, as they do where the system refuses the whole path. */
class LongLinksPosixTest {
    private val dir = newTempDir()
    private val links = TestLinks()
    private val name = "d".repeat(200)
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val levels = foldersUnderPathMax(upper, name)
    private val lowerMoved = chain(upper) / "lower"

    private fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        testPathsRefused.store(false)
        links.removeAll()
        if (followedExists(lowerMoved)) fileCalls.move(lowerMoved, lower)
        dir.deleteTree()
    }

    /** What [look] answers with every path refused as too long, so each is reached by its folders. */
    private fun <T> byFolders(look: () -> T): T {
        testPathsRefused.store(true)
        return try {
            look()
        } finally {
            testPathsRefused.store(false)
        }
    }

    /** Makes `deep`, a link through `hop` to a folder past PATH_MAX that holds the file `f` and the link `l` to it. */
    private fun linkPastPathMax(): Path {
        createDirectoriesRaw(chain(upper))
        createDirectoriesRaw(chain(lower))
        (chain(lower) / "f").writeRaw("content")
        // Before the move: Apple follows no short path to a folder this deep for a change of mode.
        (chain(lower) / "f").chmod(0b111_000_000).assertSuccess()
        chain(lower).div("l").symlinkHolding("f")
        fileCalls.move(lower, lowerMoved)
        links.make(dir / "hop", chain(upper))
        return links.make(dir / "deep", Path("hop", "lower", *Array(levels) { name }))
    }

    @Test
    fun `a folder past PATH_MAX behind a short link is listed and looked up and its files read`() {
        val deep = linkPastPathMax()
        val answers = {
            assertEquals(FileType.Directory, deep.info().assertSuccess().type)
            assertEquals(setOf(deep / "f", deep / "l"), deep.list().assertSuccess().toSet())
            assertEquals(7L, (deep / "f").info().assertSuccess().size)
            assertEquals(Ok(Path("f")), (deep / "l").readSymlink())
            assertEquals("content", (deep / "l").readText().assertSuccess())
        }

        answers()
        byFolders(answers)
    }

    @Test
    fun `a path followed by its folders leads where the system leads it`() {
        createDirectoriesRaw(dir / "a" / "b")
        createDirectoriesRaw(dir / "other")
        (dir / "a" / "f").writeRaw("in a")
        (dir / "other" / "f").writeRaw("in other")
        // Darwin's stat follows a target ending in a slash to a file, against POSIX, so only Linux can be compared.
        val slashAtFile = mapOf("slashAtFile" to "a/f/")
        val targets = mapOf(
            "relative" to "a/b",
            "absolute" to "$dir/a/f",
            "climbs" to "relative/../f",
            "slash" to "a/b/",
            "dangling" to "missing/x",
            "throughFile" to "a/f/x",
            "round" to "round2",
            "round2" to "round",
            "aboveRoot" to "${"../".repeat(60)}$dir/other/f",
            "dot" to ".",
            "dotAtFile" to "a/f/.",
            "dotAtFolder" to "a/b/.",
        ) + if (testHostOs is HostOs.Apple) emptyMap() else slashAtFile
        for ((val link = key, val target = value) in targets) links.makeHolding(dir / link, target)
        val paths = targets.keys.map { dir / it } +
            targets.keys.map { Path("$dir/$it/") } +
            targets.keys.map { Path("$dir/$it/.") } +
            listOf(Path("$dir/a/f/."), Path("$dir/a/f/")) +
            listOf(dir / "relative" / ".." / "f", dir / "dot" / "dot" / "a" / "f", dir / "missing", dir, Path("/"))

        for (path in paths) {
            assertEquals(path.outcomes(), byFolders { path.outcomes() }, "$path")
        }
        assertEquals("in a", byFolders { (dir / "climbs").readText() }.assertSuccess())
    }

    /** Each lookup's answer for this path, a failure by its error. */
    private fun Path.outcomes(): List<Any> = listOf(
        info().map { it.type to it.size },
        SystemLookups.ownInfo(this).map { it.type to it.size },
        isSymlink(),
        mayExecute(),
        permissions(),
        list().map { it.toSet() },
        readText(),
    )

    @Test
    fun `a file past PATH_MAX that may be run is told so`() {
        val deep = linkPastPathMax()

        assertEquals(Ok(true), byFolders { (deep / "f").mayExecute() })
        assertEquals(Ok(true), (deep / "f").mayExecute())
    }

    @Test
    fun `a link that holds nothing leads nowhere`() {
        val link = dir / "empty"
        // Linux makes no such link; Apple does, and answers ENOENT for following it.
        if (platform.posix.symlink("", link.toString()) != 0) return println("skipped: this system makes no empty link")
        links.make(dir / "through", Path("empty"))

        assertEquals(FileError.NotFound(dir / "through"), byFolders { (dir / "through").info() }.assertError())
    }

    @Test
    fun `more links than the system follows are a loop`() {
        (dir / "end").writeRaw("end")
        for (link in 0..LINKS_FOLLOWED) links.makeHolding(dir / "l$link", if (link == 0) "end" else "l${link - 1}")

        val looped = byFolders { (dir / "l$LINKS_FOLLOWED").info() }

        assertEquals(SystemCause.Loop, looped.assertError<FileError.Inaccessible>().cause)
        assertEquals(3L, byFolders { (dir / "l${LINKS_FOLLOWED - 1}").info() }.assertSuccess().size)
    }

    @Test
    fun `a link retargeted while the folder it led to is walked pairs no entry with a folder it did not list`() {
        val deep = linkPastPathMax()
        val other = dir / "other"
        createDirectoriesRaw(other)
        (other / "f").writeRaw("of another folder")
        val root = dir / "root"
        createDirectoriesRaw(root)
        val link = links.make(root / "link", Path("..", "deep"))
        var retargeted = false
        val lookups = HookedFolders(before = { call, at ->
            if (call == HeldCall.StatusOf && at.nameOrEmpty() == OsString("f") && !retargeted) {
                retargeted = true
                link.delete().assertSuccess()
                link.createSymlink(other).assertSuccess()
            }
        })

        val walked = byFolders { root.walkTopDownWith(lookups, Symlinks.Anywhere).assertSuccess().toList() }

        assertTrue(retargeted)
        val files = walked.mapNotNull { (it as? Result.Success)?.value as? WalkEntry.File }
        assertTrue(files.isNotEmpty())
        assertEquals(emptyList(), files.filter { it.size != 7L }, "walked $deep")
    }
}
