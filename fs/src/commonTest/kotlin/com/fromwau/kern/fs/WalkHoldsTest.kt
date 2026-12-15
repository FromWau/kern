package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which folders a walk keeps open, counted as this process's open descriptors. */
class WalkHoldsTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    private val descriptors = Path("/proc/self/fd")

    private fun openDescriptors(): Int = fileCalls.list(descriptors).size

    @Test
    fun `a walk paused at an entry holds no folder open`() {
        if (!followedExists(descriptors)) return println("skipped: no /proc/self/fd here to count open descriptors in")
        createDirectoriesRaw(dir / "sub" / "inner")
        (dir / "sub" / "a").writeRaw("a")
        // A first walk loads what it needs, such as a class from a jar the JVM then keeps open, before the count.
        val _ = dir.walkTopDown().assertSuccess().toList()
        val before = openDescriptors()
        var whileListing = 0

        val entries = dir.walkTopDown(enter = { whileListing = maxOf(whileListing, openDescriptors()); true })
            .assertSuccess()
            .iterator()
        while (entries.next().assertSuccess().path != dir / "sub" / "a") continue

        // The folder being listed is open while enter is asked, so the count sees a held folder.
        if (foldersHeldOpen) {
            assertTrue(whileListing > before, "while listing $whileListing, before $before")
        } else {
            println(NO_FOLDER_HELD)
        }
        assertEquals(before, openDescriptors())
    }
}
