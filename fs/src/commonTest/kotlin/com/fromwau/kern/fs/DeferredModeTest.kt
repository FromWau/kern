package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// Windows native holds a temp's read-only flag back until its content is in, since the flag would refuse the opens
// that write it. The folder here holds every mode back the same way, so the file by its name still has its first one.
class DeferredModeTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `an executable write builds its execute bits on the mode its file was given and not yet set`() {
        val folder = DeferringFolder(PathFolder(dir))

        WritePlan(
            path = dir / "file",
            folder = folder,
            name = OsString("file"),
            mode = WriteMode.Replace,
            ownerOnly = false,
            keptPermissions = 0b100_100_100,
            executable = true,
            modified = null,
        ).beginByRename(existed = false)
            .flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
            .assertSuccess()

        assertEquals(0b101_101_101, folder.lastSet)
    }

    @Test
    fun `a write given setuid sets it again on the mode its file was given and not yet set`() {
        val folder = DeferringFolder(PathFolder(dir))

        WritePlan(
            path = dir / "file",
            folder = folder,
            name = OsString("file"),
            mode = WriteMode.Replace,
            ownerOnly = false,
            keptPermissions = 0b100_100_100_100,
            executable = false,
            modified = null,
        ).beginByRename(existed = false)
            .flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
            .assertSuccess()

        assertEquals(0b100_100_100_100, folder.lastSet)
    }
}

/** A folder whose held files keep the modes they are given, in [lastSet], rather than set them. */
private class DeferringFolder(
    private val inner: WriteFolder,
) : WriteFolder by inner {
    var lastSet: Int? = null

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile = object : HeldFile by inner.createHeldFile(name, permissions, newMode) {
        override fun setPermissions(bits: Int) {
            lastSet = bits
        }

        override fun permissionBits(): Int? = lastSet
    }
}
