package com.fromwau.kern.fs

import com.fromwau.kern.result.assertSuccess
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.Path

class SetIdBitsJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    /** A file holding "old" with [mode], setuid, setgid and sticky bits included. */
    private fun fileWithMode(
        name: String,
        mode: Int,
    ): Path = (dir / name).writeRaw("old").also { Files.setAttribute(Paths.get(it.toString()), "unix:mode", mode) }

    private fun Path.modeBits(): Int? = info().assertSuccess().permissions?.bits

    @Test
    fun `a copy given setuid and setgid by its source keeps them`() {
        val source = fileWithMode("source", SETUID_SETGID or 0b111_101_101)
        val copy = dir / "copy"

        source.copyTo(copy, keepAttributes = true).assertSuccess()

        assertEquals(SETUID_SETGID or 0b111_101_101, copy.modeBits())
    }

    @Test
    fun `a copy given the sticky bit by its source keeps it`() {
        val source = fileWithMode("source", STICKY or 0b110_100_100)
        val copy = dir / "copy"

        source.copyTo(copy, keepAttributes = true).assertSuccess()

        assertEquals(STICKY or 0b110_100_100, copy.modeBits())
    }

    @Test
    fun `a write by rename keeps the sticky bit of the file it replaces`() {
        val file = fileWithMode("sticky", STICKY or 0b111_101_101)

        file.writeText("new", WriteMode.Replace).assertSuccess()

        assertEquals(STICKY or 0b111_101_101, file.modeBits())
    }
}

private const val SETUID_SETGID = 0b110_000_000_000
private const val STICKY = 0b001_000_000_000
