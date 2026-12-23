package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import platform.posix.O_CLOEXEC
import platform.posix.O_RDONLY
import platform.posix.close

/** A link the kernel makes to an open file whose name is gone, which leads somewhere no path names. */
class DeletedTargetLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a link to an open file with no name left is a failure where the walk has to judge its place`() {
        val file = (dir / "gone").writeRaw("gone")
        createDirectoriesRaw(dir / "other")
        val opened = openAt(WORKING_DIRECTORY, file.toOsString(), O_RDONLY or O_CLOEXEC, 0)
        fileCalls.delete(file, mustExist = true)
        try {
            val step = Path("/proc/self/fd")
                .walkTopDown(Symlinks.Anywhere, exclude = setOf(dir / "other")) { false }
                .assertSuccess()
                .single { it.relativeName() == OsString("$opened") }

            val failure = assertIs<Result.Error<WalkFailure>>(step).error
            assertEquals(SystemCause.NotFound, assertIs<FileError.Inaccessible>(failure.error).cause)
        } finally {
            close(opened)
        }
    }

    @Test
    fun `a link to an open folder with no name left is Gone and one that is the root is walked`() {
        val folder = dir / "gone"
        createDirectoriesRaw(folder)
        val opened = openAt(WORKING_DIRECTORY, folder.toOsString(), O_RDONLY or O_CLOEXEC, 0)
        fileCalls.delete(folder, mustExist = true)
        try {
            val step = Path("/proc/self/fd")
                .walkTopDown(Symlinks.Anywhere) { it.path.nameOrEmpty() == OsString("$opened") }
                .assertSuccess()
                .single { it.relativeName() == OsString("$opened") }
            val below = Path("/proc/self/fd", "$opened").walkTopDown().assertSuccess().toList()

            assertEquals(WalkSkip.Gone, assertIs<WalkEntry.Skipped>(step.assertSuccess()).why)
            assertEquals(emptyList(), below)
        } finally {
            close(opened)
        }
    }

    private fun Result<WalkEntry, WalkFailure>.relativeName(): OsString = when (this) {
        is Result.Success -> value.relative.nameOrEmpty()
        is Result.Error -> error.relative.nameOrEmpty()
    }
}
