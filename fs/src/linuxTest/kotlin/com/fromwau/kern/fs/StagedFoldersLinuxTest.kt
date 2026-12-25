package com.fromwau.kern.fs

import com.fromwau.kern.fs.test.chmod
import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.toKernPath
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.io
import com.fromwau.kern.test.support.linuxNumber
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.SystemFileSystem

class StagedFoldersLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an empty folder made between the check and the rename is AlreadyExists and stays empty`() {
        val target = dir / "pkg"
        val stage = target.makeStage().assertSuccess()
        (stage.path / "a.txt").writeRaw("mine")

        // Removed as createDirectoryAtomically removes it, whatever the rename did.
        val placed = try {
            target.placeStage(stage.path, afterCheck = { createDirectoriesRaw(target) })
        } finally {
            stage.remove()
        }

        assertEquals(Err(FileError.AlreadyExists(target, FileType.Directory)), placed)
        assertEquals(emptyList(), SystemFileSystem.list(target.io).map { it.toKernPath() })
        assertEquals(listOf(target), SystemFileSystem.list(dir.io).map { it.toKernPath() })
    }

    @Test
    fun `a stage the umask makes 000 is held without reading it and placed as made`() {
        val writer = dir.writer().assertSuccess()

        val made = withUmask(0b111_111_111) { writer.createDirectoryAtomically("pkg") { } }
        writer.close()

        assertEquals(Ok(Unit), made)
        assertEquals(0, (dir / "pkg").permissions().assertSuccess()?.bits)
        (dir / "pkg").chmod(0b111_000_000).assertSuccess()
    }

    @Test
    fun `EINVAL from renameat2 is Unavailable as a file system that does not take the flag`() {
        assertEquals(NoReplaceRename.Unavailable, noReplaceFailure(Errno.EINVAL.linuxNumber) { error("not Failed") })
    }
}
