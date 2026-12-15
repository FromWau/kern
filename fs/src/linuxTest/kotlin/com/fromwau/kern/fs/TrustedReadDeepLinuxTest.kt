@file:OptIn(ExperimentalForeignApi::class)

package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.cinterop.ExperimentalForeignApi
import platform.posix.O_DIRECTORY
import platform.posix.O_RDONLY
import platform.posix.close
import platform.posix.fchdir

/** A working directory past PATH_MAX, where a link's real path cannot be had though the link can be looked up. */
class TrustedReadDeepLinuxTest {
    private val dir = newTempDir()
    private val deep = dir / "deep"
    private val dotfiles = (dir / "dotfiles").also { createDirectoriesRaw(it) }
    private val real = (dotfiles / "app.toml").writeRaw("a = 1")
    private val name = OsString("d".repeat(200))

    @AfterTest
    fun cleanUp() {
        removeDeepTree()
        dir.deleteTree()
    }

    /** Makes [LEVELS] folders named [name] in [deep], one in the other, answering the last one open. */
    private fun makeDeepTree(): Int {
        createDirectoriesRaw(deep)
        var folder = openAt(WORKING_DIRECTORY, deep.toOsString(), O_RDONLY or O_DIRECTORY, 0)
        repeat(LEVELS) {
            check(makeFolderAt(folder, name, 0b111_000_000) == 0)
            val next = openAt(folder, name, O_RDONLY or O_DIRECTORY, 0)
            close(folder)
            folder = next
        }
        return folder
    }

    /** Removes what [makeDeepTree] made and the link in its last folder, each by its folder. */
    private fun removeDeepTree() {
        val folders = mutableListOf(openAt(WORKING_DIRECTORY, deep.toOsString(), O_RDONLY or O_DIRECTORY, 0))
        if (folders.last() < 0) return
        while (true) {
            val next = openAt(folders.last(), name, O_RDONLY or O_DIRECTORY, 0)
            if (next < 0) break
            folders += next
        }
        val _ = removeAt(folders.last(), OsString("app.toml"), isFolder = false)
        for (level in folders.indices.reversed()) {
            if (level < folders.lastIndex) {
                val _ = removeAt(folders[level], name, isFolder = true)
            }
            close(folders[level])
        }
    }

    @Test
    fun `a trusted read of a link whose real path cannot be had fails as looking that path up does`() {
        dotfiles.chmod(0b111_111_000).assertSuccess()
        if (!hasPermissions()) return
        val previous = currentDirectory()
        val last = makeDeepTree()
        try {
            check(fchdir(last) == 0)
            val link = Path("app.toml")
            link.createSymlink(real).assertSuccess()
            assertIs<Result.Success<*>>(link.info())
            val lookedUp = link.canonicalPath().assertError<FileError.LookupError>()

            assertEquals(lookedUp, link.readBytes(trusted = true).assertError<FileError.ReadFileError>())
        } finally {
            changeDirectory(previous)
            close(last)
        }
    }

    private companion object {
        /** Enough folders of 200 bytes each to take the working directory well past PATH_MAX. */
        const val LEVELS = 25
    }
}
