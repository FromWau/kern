package com.fromwau.kern.dirs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PrivateFolderTest {
    private val me = 1000L

    private fun folder(
        ownerId: Long = me,
        mode: Int = 0b111_000_000,
        isDirectory: Boolean = true,
    ) = FolderStatus(isDirectory, ownerId, mode)

    @Test
    fun `a folder of this user with mode 0700 is private whatever its type and special bits`() {
        val directoryType = 0b100_000_000_000_000
        val sticky = 0b1_000_000_000

        assertTrue(folder().isPrivateTo(me))
        assertTrue(folder(mode = directoryType or sticky or 0b111_000_000).isPrivateTo(me))
    }

    @Test
    fun `a folder with any group or other bit or missing an owner bit is not private`() {
        val modes = listOf(0b111_100_000, 0b111_000_001, 0b101_000_000, 0b011_000_000, 0b110_000_000)

        assertEquals(List(modes.size) { false }, modes.map { folder(mode = it).isPrivateTo(me) })
    }

    @Test
    fun `a file or a folder of another user or no user id to compare with is not private`() {
        assertFalse(folder(isDirectory = false).isPrivateTo(me))
        assertFalse(folder(ownerId = 0).isPrivateTo(me))
        assertFalse(folder().isPrivateTo(null))
    }
}
