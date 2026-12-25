package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.FileSystemLoopException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException
import java.nio.file.NotLinkException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProcLevelAndroidTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `without proc a folder is reached by its path`() {
        createDirectoriesRaw(dir / "sub")

        val level = assertIs<PathLevel>(openLevel(dir.realPath().assertSuccess(), procHere = false))

        level.child(OsString("sub")).use { assertEquals(emptyList(), it.list()) }
    }

    @Test
    fun `a failure keeps its class and tells the real path`() {
        val link = "/proc/self/fd/7"
        val failures = listOf<FileSystemException>(
            AccessDeniedException("$link/a", "$link/b", "why"),
            AtomicMoveNotSupportedException("$link/a", "$link/b", "why"),
            DirectoryNotEmptyException("$link/a"),
            FileAlreadyExistsException("$link/a", "$link/b", "why"),
            FileSystemException("$link/a", "$link/b", "why"),
            FileSystemLoopException("$link/a"),
            NoSuchFileException("$link/a", "$link/b", "why"),
            NotDirectoryException("$link/a"),
            NotLinkException("$link/a", "$link/b", "why"),
        )
        for (failure in failures) {
            for (real in listOf("/", "/real/")) {
                val renamed = failure.renamed(from = Path(link), to = Path(real))

                assertEquals(failure::class, renamed::class)
                assertEquals(failure.message?.replace("$link/", real), renamed.message)
                assertEquals(failure.ioCause(), renamed.ioCause())
            }
        }
    }
}
