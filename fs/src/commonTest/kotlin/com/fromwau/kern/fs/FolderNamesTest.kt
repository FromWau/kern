package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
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
            FolderRead.Entry(OsString(".")),
            FolderRead.Entry(OsString("a")),
            FolderRead.Entry(OsString("..")),
            FolderRead.Entry(OsString("..b")),
            FolderRead.End,
        )

        assertEquals(listOf(OsString("a"), OsString("..b")), folderNames(read, failure = { error("no read failed") }))
    }

    @Test
    fun `a failed read throws the failure of its errno`() {
        val read = reads(FolderRead.Entry(OsString("a")), FolderRead.Failed(5))

        val thrown = assertFailsWith<IllegalStateException> {
            folderNames(read, failure = { IllegalStateException("errno $it") })
        }

        assertEquals("errno 5", thrown.message)
    }

    @Test
    fun `only dot and dot dot are dot names`() {
        assertTrue(OsString(".").isDotName())
        assertTrue(OsString("..").isDotName())
        assertFalse(OsString("...").isDotName())
        assertFalse(OsString(".a").isDotName())
        assertFalse(OsString("").isDotName())
    }
}
