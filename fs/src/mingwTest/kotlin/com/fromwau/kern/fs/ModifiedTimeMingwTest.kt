package com.fromwau.kern.fs

import com.fromwau.kern.result.assertError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.time.Instant

/** The modification times Windows cannot be given, which SetFileTime reads as instructions rather than times. */
class ModifiedTimeMingwTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a modifiedAt of FILETIME zero or all ones fails rather than leaving another time`() {
        // Zero means leave the time alone, and all ones stop updating it through this handle.
        val times = listOf(Instant.parse("1601-01-01T00:00:00Z"), Instant.parse("1600-12-31T23:59:59.9999999Z"))

        for ((val index, val time = value) in times.withIndex()) {
            (dir / "old-$index.txt").writeText("dated", modifiedAt = time).assertError<FileError.WriteFailed>()
        }
    }
}
