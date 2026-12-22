package com.fromwau.kern.fs

import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** Which folders a walk keeps open, read from this process's open descriptors. */
class WalkHoldsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a walk paused at an entry holds no folder open`() {
        if (heldOpenAtOrBelow(dir) == null) return println("skipped: no /proc/self/fd here to read open descriptors in")
        createDirectoriesRaw(dir / "sub" / "inner")
        (dir / "sub" / "a").writeRaw("a")
        val whileListing = mutableListOf<String>()

        val entries = dir.walkTopDown(enter = { whileListing += heldOpenAtOrBelow(dir).orEmpty(); true })
            .assertSuccess()
            .iterator()
        while (entries.next().assertSuccess().path != dir / "sub" / "a") continue

        // The folder being listed is open while enter is asked, so a held folder shows.
        if (foldersHeldOpen) {
            assertNotEquals(emptyList(), whileListing.toList(), "held open while listing")
        } else {
            println(NO_FOLDER_HELD)
        }
        assertEquals(emptyList(), heldOpenAtOrBelow(dir), "held open while paused")
    }
}
