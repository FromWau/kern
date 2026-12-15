package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Paths every platform takes, past Windows' old 260-character limit and with letters outside ASCII. */
class WidePathsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        val _ = dir.deleteRecursively()
    }

    @Test
    fun `a file below a path longer than 260 characters is written read listed moved and deleted`() =
        roundTrip(folder = Path(dir, "a".repeat(100), "b".repeat(100), "c".repeat(100)))

    @Test
    fun `a file in a folder named with letters outside ASCII is written read listed moved and deleted`() =
        roundTrip(folder = Path(dir, "Jürgen"))

    @Test
    fun `cafe with an accent and a Han name round trip through the wide calls`() {
        val cafe = Path(dir, "café.txt")
        val han = Path(dir, "中.txt")
        cafe.writeText("x").assertSuccess()
        han.writeText("x").assertSuccess()

        assertEquals(listOf(cafe, han).sorted(), dir.list().assertSuccess().sorted())
        assertEquals(Ok("x"), cafe.readText())
        assertEquals(Ok("x"), han.readText())
    }

    private fun roundTrip(folder: Path) {
        folder.createDirectories().assertSuccess()
        val file = Path(folder, "größe.txt")
        file.writeText("one").assertSuccess()
        file.writeText("two").assertSuccess()

        assertEquals(Ok("two"), file.readText())
        assertEquals(Ok(listOf(file)), folder.list())
        val moved = Path(folder, "maß.txt")
        file.moveTo(moved).assertSuccess()
        assertEquals(Ok(listOf(moved)), folder.list())
        moved.delete().assertSuccess()
        assertFalse(moved.exists())
        assertEquals(Ok(emptyList()), folder.list())
    }
}
