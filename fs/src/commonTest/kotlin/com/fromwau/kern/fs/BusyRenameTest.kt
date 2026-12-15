package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// Linux answers EBUSY for a rename over a file that is a mount point, such as one bind-mounted into a container.
class BusyRenameTest {
    private val dir = newTempDir()
    private val file = (dir / "hosts").writeRaw("old")

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun write(mode: WriteMode): Result<Written, FileError.WriteFileError> = WritePlan(
        path = file,
        folder = BusyFolder(PathFolder(dir)),
        name = file.nameOrEmpty(),
        mode = mode,
        ownerOnly = false,
        keptPermissions = null,
        executable = false,
        modified = null,
    ).beginByRename(existed = true).flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }

    @Test
    fun `an Auto write whose rename is refused as busy writes the file in place and leaves no temp`() {
        val written = write(WriteMode.Auto).assertSuccess()

        assertEquals(WriteWay.InPlace, written.way)
        assertEquals("new", file.readRaw())
        assertEquals(listOf(file), dir.list().assertSuccess().toList())
    }

    @Test
    fun `an Atomic or Replace write whose rename is refused as busy fails as Busy and leaves the file`() {
        val failed = listOf(WriteMode.Atomic, WriteMode.Replace).map { mode ->
            when (val written = write(mode)) {
                is Result.Success -> null
                is Result.Error -> (written.error as? FileError.WriteFailed)?.cause
            }
        }

        assertEquals(listOf(SystemCause.Busy, SystemCause.Busy), failed)
        assertEquals("old", file.readRaw())
        assertEquals(listOf(file), dir.list().assertSuccess().toList())
    }
}

/** A folder whose held files cannot be renamed, as Linux refuses a rename over a mount point. */
private class BusyFolder(private val inner: WriteFolder) : WriteFolder by inner {
    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = object : HeldFile by inner.createHeldFile(name, permissions, newMode) {
        override fun moveTo(target: Path) = throw OsCallFailure(SystemCause.Busy, target, "Device or resource busy")
    }
}
