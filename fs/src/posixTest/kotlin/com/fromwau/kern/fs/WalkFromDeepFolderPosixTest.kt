@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.chdir
import platform.posix.close
import platform.posix.fchdir

/** A walk of a relative path from a working directory whose own path is longer than PATH_MAX. */
class WalkFromDeepFolderPosixTest {
    private val dir = newTempDir()
    private val name = "d".repeat(200)
    private val upper = dir / "upper"
    private val lower = dir / "lower"
    private val levels = foldersUnderPathMax(upper, name)
    private val lowerMoved = chain(upper) / "lower"
    private val before = openAt(WORKING_DIRECTORY, OsString("."), O_RDONLY or O_CLOEXEC, 0)

    private fun chain(from: Path): Path = (1..levels).fold(from) { path, _ -> path / name }

    @AfterTest
    fun cleanUp() {
        check(fchdir(before) == 0)
        close(before)
        if (followedExists(lowerMoved)) fileCalls.move(lowerMoved, lower)
        dir.deleteTree()
    }

    private fun enterFolderPastPathMax() {
        createDirectoriesRaw(chain(upper))
        createDirectoriesRaw(chain(lower) / "k")
        (chain(lower) / "k" / "f").writeRaw("f")
        createLink(chain(lower) / "k" / "link", Path("f"))?.let { throw it }
        fileCalls.move(lower, lowerMoved)
        check(chdir(lowerMoved.toString()) == 0)
        repeat(levels) { check(chdir(name) == 0) }
    }

    @Test
    fun `a walk of the working directory past PATH_MAX or of a folder in it lists the tree`() {
        enterFolderPastPathMax()

        for (symlinks in listOf(Symlinks.Inside, Symlinks.Anywhere)) {
            val here = Path(".").walkTopDown(symlinks).assertSuccess().map { it.assertSuccess().relative }.toList()
            val below = Path("k").walkTopDown(symlinks).assertSuccess().map { it.assertSuccess().relative }.toList()

            assertEquals(listOf(Path("k"), Path("k", "f"), Path("k", "link")), here, "$symlinks")
            assertEquals(listOf(Path("f"), Path("link")), below, "$symlinks")
        }
    }
}
