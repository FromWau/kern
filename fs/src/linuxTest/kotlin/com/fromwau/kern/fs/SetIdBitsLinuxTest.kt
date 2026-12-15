package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SetIdBitsLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** A file holding "old" with [mode], setuid, setgid and sticky bits included. */
    private fun fileWithMode(name: String, mode: Int): Path = (dir / name).writeRaw("old").also { it.setMode(mode) }

    @Test
    fun `every write mode leaves out the setuid and setgid bits of the file it replaces`() {
        val modes = listOf(WriteMode.Auto, WriteMode.Atomic, WriteMode.Replace, WriteMode.InPlace)
        val written = modes.associateWith { mode ->
            val file = fileWithMode("$mode", SETUID_SETGID or 0b111_101_101)
            file.writeText("new", mode).assertSuccess()
            file.fullMode()
        }

        assertEquals(modes.associateWith { 0b111_101_101 }, written)
    }

    @Test
    fun `a writer write leaves out the setuid and setgid bits of the file it replaces`() {
        val writer = dir.writer().assertSuccess()
        val renamed = fileWithMode("renamed", SETUID_SETGID or 0b111_101_101)
        val inPlace = fileWithMode("in-place", SETUID_SETGID or 0b111_101_101)

        writer.writeText(renamed.nameOrEmpty(), "new").assertSuccess()
        writer.writeText(inPlace.nameOrEmpty(), "new", inPlace = true).assertSuccess()
        writer.close()

        assertEquals(listOf(0b111_101_101, 0b111_101_101), listOf(renamed.fullMode(), inPlace.fullMode()))
    }

    @Test
    fun `a write by rename keeps the sticky bit of the file it replaces`() {
        val file = fileWithMode("sticky", STICKY or 0b111_101_101)

        file.writeText("new").assertSuccess()

        assertEquals(STICKY or 0b111_101_101, file.fullMode())
    }

    @Test
    fun `an executable write in place leaves out the setuid and setgid bits it adds execute bits to`() {
        val file = fileWithMode("run", SETUID_SETGID or 0b110_110_100)

        file.writeText("new", WriteMode.InPlace, executable = true).assertSuccess()

        assertEquals(0b111_111_101, file.fullMode())
    }

    @Test
    fun `a write given permissions by its caller applies them as given`() {
        val source = fileWithMode("source", SETUID_SETGID or 0b111_101_101)
        val copy = dir / "copy"

        source.copyTo(copy, keepAttributes = true).assertSuccess()

        assertEquals(SETUID_SETGID or 0b111_101_101, copy.fullMode())
    }
}

private const val SETUID_SETGID = 0b110_000_000_000
private const val STICKY = 0b001_000_000_000
