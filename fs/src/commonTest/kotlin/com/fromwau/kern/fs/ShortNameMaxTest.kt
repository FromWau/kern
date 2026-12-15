package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// eCryptfs takes names of about 143 bytes, and some FUSE file systems fewer than 255.
class ShortNameMaxTest {
    private val dir = newTempDir()

    // 110 bytes: the file fits a 143-byte limit, its `.<name>.<id>.tmp` and partial backup do not.
    private val file = (dir / "a".repeat(110)).writeRaw("old")

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun plan(mode: WriteMode) = WritePlan(
        path = file,
        folder = ShortNamesFolder(PathFolder(dir), longest = 143),
        name = file.nameOrEmpty(),
        mode = mode,
        ownerOnly = false,
        keptPermissions = null,
        executable = false,
        modified = null,
    )

    private fun Result<OpenWrite, FileError.WriteFileError>.put(): Result<Written, FileError.WriteFileError> =
        flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }

    @Test
    fun `a temp name the file system finds too long is made again as the short temp`() {
        val written = plan(WriteMode.Atomic).beginByRename(existed = true).put().assertSuccess()

        assertEquals(WriteWay.Renamed, written.way)
        assertEquals("new", file.readRaw())
        assertEquals(listOf(file), fileCalls.list(dir))
    }

    @Test
    fun `a partial backup name the file system finds too long is NameTooLong and changes nothing`() {
        val written = plan(WriteMode.InPlace).beginInPlace(existed = true).put()

        val backupBytes = file.nameOrEmpty().byteSize() + 47
        assertEquals(Err(FileError.NameTooLong(file, LongName.PartialBackup, backupBytes)), written)
        assertEquals("old", file.readRaw())
        assertEquals(listOf(file), fileCalls.list(dir))
    }
}

/** A folder on a file system that refuses a name of more than [longest] bytes with ENAMETOOLONG. */
private class ShortNamesFolder(
    private val inner: WriteFolder,
    private val longest: Int,
) : WriteFolder by inner {
    private fun refuseLong(name: OsString) {
        if (name.byteSize() > longest) {
            throw OsCallFailure(SystemCause.NameTooLong, pathOf(name), "File name too long")
        }
    }

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        refuseLong(name)
        return inner.createHeldFile(name, permissions, newMode)
    }

    override fun backUp(
        from: OsString,
        to: OsString,
        ownerOnly: Boolean,
    ): HeldFile {
        refuseLong(to)
        return inner.backUp(from, to, ownerOnly)
    }
}
