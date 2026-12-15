package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.flatMap
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.Buffer
import kotlinx.io.RawSink

// Linux clears these bits on a write by a process without CAP_FSETID, so only root would see them kept: the folder
// reports them and records the modes the write sets instead.
class SetIdBitsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private fun plan(
        folder: WriteFolder,
        mode: WriteMode,
        keptPermissions: Int? = null,
        name: String = "file",
    ) = WritePlan(
        path = dir / name,
        folder = folder,
        name = OsString(name),
        mode = mode,
        ownerOnly = false,
        keptPermissions = keptPermissions,
        executable = false,
        modified = null,
    )

    @Test
    fun `a write by rename gives its new file the mode of the file it replaces without setuid and setgid`() {
        (dir / "file").writeRaw("old")
        val folder = ReportingFolder(PathFolder(dir), reported = SETUID_SETGID or 0b111_101_101)

        plan(folder, WriteMode.Replace)
            .beginByRename(existed = true)
            .flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
            .assertSuccess()

        assertEquals(listOf(0b111_101_101), folder.set)
    }

    @Test
    fun `a write in place clears the setuid and setgid bits of the file it empties`() {
        (dir / "file").writeRaw("old")
        val folder = ReportingFolder(PathFolder(dir), reported = SETUID_SETGID or 0b111_101_101)

        plan(folder, WriteMode.InPlace)
            .beginInPlace(existed = true)
            .flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
            .assertSuccess()

        assertEquals(listOf(0b111_101_101), folder.set)
    }

    @Test
    fun `a write given setuid and setgid by its caller sets them again once the content is in`() {
        val folder = ReportingFolder(PathFolder(dir), reported = 0b111_101_101)

        plan(folder, WriteMode.Replace, keptPermissions = SETUID_SETGID or 0b111_101_101)
            .beginByRename(existed = false)
            .flatMap { it.put { sink -> sink.write("new".encodeToByteArray()) } }
            .assertSuccess()

        assertEquals(SETUID_SETGID or 0b111_101_101, folder.setAfterContent)
    }
}

private const val SETUID_SETGID = 0b110_000_000_000

/**
 * A folder whose files report [reported] as their mode, as a setuid file root wrote would, and that records in [set]
 * every mode a write gives a file in it.
 */
private class ReportingFolder(
    private val inner: WriteFolder,
    private val reported: Int,
) : WriteFolder by inner {
    val set = mutableListOf<Int>()

    /** The last mode set on a held file once content went into it, or null for none. */
    var setAfterContent: Int? = null

    private var contentIn = false

    override fun permissionBits(name: OsString): Int = reported

    override fun createHeldFile(
        name: OsString,
        permissions: Int?,
        newMode: Int,
    ): HeldFile {
        val held = inner.createHeldFile(name, permissions, newMode)
        return object : HeldFile by held {
            override fun setPermissions(bits: Int) {
                set += bits
                if (contentIn) setAfterContent = bits
            }

            override fun permissionBits(): Int = reported

            override fun sink(): RawSink {
                val sink = held.sink()
                return object : RawSink by sink {
                    override fun write(
                        source: Buffer,
                        byteCount: Long,
                    ) {
                        contentIn = true
                        sink.write(source, byteCount)
                    }
                }
            }
        }
    }

    override fun openSink(
        name: OsString,
        append: Boolean,
        permissions: Int?,
        newMode: Int,
    ): FileSink = object : FileSink by inner.openSink(name, append, permissions, newMode) {
        override fun permissionBits(): Int = reported

        override fun setPermissions(bits: Int) {
            set += bits
        }
    }
}
