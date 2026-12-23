package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A walk where a place's real path is too long and the platform has no way to work it out, as Node.js on macOS without
 * `node:ffi`.
 */
class WalkUnnamedPlacesTest {
    private val dir = newTempDir()
    private val root = dir / "root"
    private val links = TestLinks()

    init {
        createDirectoriesRaw(root / "a" / "b")
        createDirectoriesRaw(dir / "out")
        (root / "a" / "f").writeRaw("f")
        (dir / "out" / "secret").writeRaw("secret")
    }

    @AfterTest
    fun cleanUp() {
        links.removeAll()
        dir.deleteTree()
    }

    /** The file system's lookups, but for a real path [tooLong] to tell at [place] and through it. */
    private class Unnamed(private val place: Path) : WalkLookups by SystemLookups {
        override val pastLimit: WalkLookups? = null

        override fun openFolder(
            path: Path,
            followLast: Boolean,
            toList: Boolean,
        ): OpenFolder? = null

        override fun realOrNull(path: Path): Path? =
            if (path.startsWith(place)) null else SystemLookups.realOrNull(path)

        override fun realPath(path: Path): Result<Path, FileError.LookupError> =
            if (path.startsWith(place)) Err(tooLong(path)) else SystemLookups.realPath(path)

        override fun resolvedFrom(
            folder: RealFolder,
            link: Path,
        ): Resolved? = if (link.startsWith(place)) null else SystemLookups.resolvedFrom(folder, link)
    }

    private fun walked(
        unnamed: Path,
        symlinks: Symlinks,
    ): List<Any> = root.walkTopDownWith(Unnamed(unnamed), symlinks).assertSuccess().toList().map { step ->
        when (step) {
            is Result.Success -> step.value.relative
            is Result.Error -> step.error.error
        }
    }

    @Test
    fun `a root whose real path cannot be told is the one failure of its walk`() {
        for (symlinks in Symlinks.entries) assertEquals(listOf<Any>(tooLong(root)), walked(root, symlinks), "$symlinks")
    }

    @Test
    fun `a folder whose real path cannot be told is yielded before its failure and never listed`() {
        for (symlinks in Symlinks.entries) {
            assertEquals(listOf(Path("a"), tooLong(root / "a")), walked(root / "a", symlinks), "$symlinks")
        }
    }

    @Test
    fun `a link to a folder whose real path cannot be told is a failure and never followed`() {
        if (!anyLinkTargetHere) return println(NO_LINK_OUT)
        val link = links.make(root / "link", Path("..", "out"))

        for (symlinks in listOf(Symlinks.Inside, Symlinks.Anywhere)) {
            val seen = walked(link, symlinks)
            assertEquals(1, seen.count { it == tooLong(link) }, "$symlinks: $seen")
            assertEquals(emptyList(), seen.filter { it == Path("link", "secret") }, "$symlinks")
        }
    }

    private companion object {
        fun tooLong(path: Path): FileError.LookupError = FileError.Inaccessible(path, SystemCause.NameTooLong, null)
    }
}
