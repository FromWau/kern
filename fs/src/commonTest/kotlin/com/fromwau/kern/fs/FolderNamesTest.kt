package com.fromwau.kern.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FolderNamesTest {
    private fun reads(vararg read: FolderRead): () -> FolderRead {
        val left = ArrayDeque(read.toList())
        return { left.removeFirst() }
    }

    @Test
    fun `the names read up to the end leave out dot and dot dot`() {
        val read = reads(
            FolderRead.Entry("."),
            FolderRead.Entry("a"),
            FolderRead.Entry(".."),
            FolderRead.Entry("..b"),
            FolderRead.End,
        )

        assertEquals(listOf("a", "..b"), folderNames(read, failure = { error("no read failed") }))
    }

    @Test
    fun `a failed read throws the failure of its errno`() {
        val read = reads(FolderRead.Entry("a"), FolderRead.Failed(5))

        val thrown = assertFailsWith<IllegalStateException> {
            folderNames(read, failure = { IllegalStateException("errno $it") })
        }

        assertEquals("errno 5", thrown.message)
    }

    @Test
    fun `only dot and dot dot are dot names`() {
        assertTrue(".".isDotName())
        assertTrue("..".isDotName())
        assertFalse("...".isDotName())
        assertFalse(".a".isDotName())
        assertFalse("".isDotName())
    }
}
