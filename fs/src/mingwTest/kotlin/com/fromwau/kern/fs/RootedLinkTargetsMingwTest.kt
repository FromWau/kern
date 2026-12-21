package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A link target rooted on no drive, `\name`, is read on the drive of the link, so it is measured with that drive. */
class RootedLinkTargetsMingwTest {
    private val dir = newTempDir()
    private val link = dir / "link"

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a link to a rooted target 300 units long is stored verbatim on its drive and leads to the file`() {
        assertLinkReachesFileRootedAt(units = 300)
    }

    @Test
    fun `a link to a rooted target 260 units long only with its drive is stored verbatim and leads to the file`() {
        assertLinkReachesFileRootedAt(units = 259)
    }

    private fun assertLinkReachesFileRootedAt(units: Int) {
        val file = fileRootedAt(units).writeRaw("far")
        val full = file.windowsSpelling()
        val rooted = full.drop(DRIVE_UNITS)
        assertEquals(units, rooted.length)

        assertEquals(Ok(Unit), link.createSymlink(Path(rooted)))

        assertEquals(Ok(Path(VERBATIM_PREFIX + full)), link.readSymlink())
        assertEquals(Ok("far"), link.readText())
    }

    /** A file below [dir], in folders made for it, whose path without its drive is [units] long. */
    private fun fileRootedAt(units: Int): Path {
        val start = dir.windowsSpelling()
        check(start.length > DRIVE_UNITS && start[1] == ':' && start[2] == '\\') { "$dir is not on a drive" }
        var folder = dir
        var left = units - (start.length - DRIVE_UNITS) - 1
        while (left > MAX_NAME) {
            folder = folder / "d".repeat(FOLDER_NAME)
            left -= FOLDER_NAME + 1
        }
        createDirectoriesRaw(folder)
        return folder / "f".repeat(left)
    }
}

// The `C:` a rooted path is read on.
private const val DRIVE_UNITS = 2

private const val MAX_NAME = 255

private const val FOLDER_NAME = 100
