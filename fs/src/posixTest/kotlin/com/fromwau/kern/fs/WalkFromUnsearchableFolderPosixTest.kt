@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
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

/** A walk of the working directory when a folder above it may not be searched, so no path from the root reaches it. */
class WalkFromUnsearchableFolderPosixTest {
    private val dir = newTempDir()
    private val before = openAt(WORKING_DIRECTORY, OsString("."), O_RDONLY or O_CLOEXEC, 0)

    @AfterTest
    fun cleanUp() {
        check(fchdir(before) == 0)
        close(before)
        dir.deleteTree()
    }

    @Test
    fun `the working directory below a folder this user may not search is walked and read`() {
        val here = dir / "closed" / "here"
        createDirectoriesRaw(here / "k")
        (here / "k" / "f").writeRaw("f")
        createLink(here / "link", Path("k", "f"))?.let { throw it }
        check(chdir(here.toString()) == 0)

        (dir / "closed").withMode(0, stillWorks = { (dir / "closed").list() is Result.Success }) {
            val walked = Path(".").walkTopDown(Symlinks.Inside).assertSuccess().map { it.assertSuccess() }.toList()

            assertEquals(listOf(Path("link"), Path("k"), Path("k", "f")), walked.map { it.relative })
            val texts = walked.filterIsInstance<WalkEntry.File>().map { it.readText().assertSuccess() }
            assertEquals(listOf("f", "f"), texts)
        }
    }
}
