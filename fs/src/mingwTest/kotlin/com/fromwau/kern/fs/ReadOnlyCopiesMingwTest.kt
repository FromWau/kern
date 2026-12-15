package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The read-only flag, which refuses the opens that write a file, goes on a copy only once its content is in. */
class ReadOnlyCopiesMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    private val readOnly = 0b100_100_100

    private fun readOnlySource(): Path = (dir / "a.txt").writeRaw("old").also { setFilePermissions(it, readOnly) }

    @Test
    fun `a copy that keeps the attributes of a read-only file holds its content and ends read-only`() {
        val copy = dir / "b.txt"

        readOnlySource().copyTo(copy, keepAttributes = true).assertSuccess()

        assertEquals("old", copy.readRaw())
        assertEquals(readOnly, permissionBits(copy))
    }

    @Test
    fun `an executable copy of a read-only file ends read-only`() {
        val copy = dir / "b.txt"

        readOnlySource().copyTo(copy, executable = true, keepAttributes = true).assertSuccess()

        assertEquals("old", copy.readRaw())
        assertEquals(readOnly, permissionBits(copy))
    }

    @Test
    fun `the copy a write makes of a read-only file holds its content and ends read-only`() {
        val copy = dir / ".a.txt.$A_WRITE_ID.bak"

        copyFile(from = readOnlySource(), to = copy).close()

        assertEquals("old", copy.readRaw())
        assertEquals(readOnly, permissionBits(copy))
    }
}
