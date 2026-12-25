package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// On a system whose rename that refuses a folder is reached through node:ffi: Linux, macOS and Windows.
class StagedFoldersNodeTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an empty folder made between the check and the rename is AlreadyExists and stays empty`() {
        val target = dir / "pkg"
        val stage = target.makeStage().assertSuccess()
        val _ = (stage.path / "a.txt").writeText("mine").assertSuccess()

        // Removed as createDirectoryAtomically removes it, whatever the rename did.
        val placed = try {
            target.placeStage(stage.path, afterCheck = { target.createDirectories().assertSuccess() })
        } finally {
            stage.remove()
        }

        assertEquals(Err(FileError.AlreadyExists(target, FileType.Directory)), placed)
        assertEquals(Ok(emptyList()), target.list())
    }

    @Test
    fun `an empty folder made as a Writer places its stage is AlreadyExists and stays empty`() {
        val target = dir.realPath().assertSuccess() / "pkg"
        val writer = dir.writer().assertSuccess()
        val stage = writer.makeStage(OsString("pkg")).assertSuccess()

        val placed = try {
            writer.placeStage(OsString("pkg"), stage, afterCheck = {
                target.createDirectories().assertSuccess()
            })
        } finally {
            writer.removeStage(stage)
            writer.close()
        }

        assertEquals(Err(FileError.AlreadyExists(target, FileType.Directory)), placed)
        assertEquals(Ok(emptyList()), target.list())
    }
}
