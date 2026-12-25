package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import kotlin.test.Test
import kotlin.test.assertEquals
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

        assertEquals(listOf(OsString("a"), OsString("..b")), folderNames(read).orNull())
    }

    @Test
    fun `a failed read answers its errno`() {
        val read = reads(FolderRead.Entry(OsString("a")), FolderRead.Failed(5))

        assertEquals(5, (folderNames(read) as Answer.Failed).errno)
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
