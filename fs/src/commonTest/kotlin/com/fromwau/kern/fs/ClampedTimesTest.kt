package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

// A file system that cannot hold a time keeps another and answers success, as FAT does before 1980; none here does.
class ClampedTimesTest {
    private val dir = newTempDir()
    private val file = (dir / "dated.txt").writeRaw("old")
    private val asked = Instant.parse("1975-01-01T00:00:00Z")

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun write(inPlace: Boolean): Result<Written, FileError.WriteFileError> {
        val plan = WritePlan(
            path = file,
            folder = ClampingFolder(PathFolder(dir)),
            name = file.nameOrEmpty(),
            mode = if (inPlace) WriteMode.InPlace else WriteMode.Replace,
            ownerOnly = false,
            keptPermissions = null,
            executable = false,
            modified = asked,
        )
        val begun = if (inPlace) plan.beginInPlace(existed = true) else plan.beginByRename(existed = true)
        return begun.flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
    }

    @Test
    fun `a rename write given a time the file system keeps as another fails and leaves the file`() {
        write(inPlace = false).assertError<FileError.WriteFailed>()

        assertEquals("old", file.readRaw())
        assertEquals(listOf(file), dir.list().assertSuccess().toList())
    }

    @Test
    fun `an in-place write given a time the file system keeps as another fails and is undone`() {
        write(inPlace = true).assertError<FileError.WriteFailed>()

        assertEquals("old", file.readRaw())
        assertEquals(listOf(file), dir.list().assertSuccess().toList())
    }

    @Test
    fun `a time set that the file system keeps as another throws naming the file`() {
        val failure = assertFailsWith<OsCallFailure> {
            setKeptModifiedTime(file, asked, set = { writeLastModified(file, fatFloor(it)) }) {
                fileInfoAt(file).modifiedAt
            }
        }

        assertEquals(file, failure.path)
    }
}

private val FAT_FLOOR = Instant.parse("1980-01-01T00:00:00Z")

/** [time] as FAT keeps it: one before its earliest is its earliest. */
private fun fatFloor(time: Instant): Instant = maxOf(time, FAT_FLOOR)

/** A folder whose files keep each modification time as FAT does, clamped to its earliest. */
private class ClampingFolder(private val inner: WriteFolder) : WriteFolder by inner {
    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        val held = inner.createHeldFile(name, permissions, newMode)
        return object : HeldFile by held {
            override fun setModifiedTime(time: Instant) = held.setModifiedTime(fatFloor(time))
        }
    }

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink {
        val sink = inner.openSink(name, append, permissions, newMode)
        return object : FileSink by sink {
            override fun setModifiedTime(time: Instant) = sink.setModifiedTime(fatFloor(time))
        }
    }
}
