package com.fromwau.kern.fs

import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.Path

class SymlinksTest {
    @Test
    fun `a verbatim drive path loses its prefix and is spelled with slashes`() {
        assertEquals("C:/Users/me", inKotlinxSpelling("\\\\?\\C:\\Users\\me"))
    }

    @Test
    fun `a verbatim UNC path becomes a plain UNC path spelled with slashes`() {
        assertEquals("//server/share/x", inKotlinxSpelling("\\\\?\\UNC\\server\\share\\x"))
    }

    @Test
    fun `a verbatim path that is neither a drive nor UNC keeps its prefix and stays absolute`() {
        val volume = "Volume{01234567-89ab-cdef-0123-456789abcdef}"

        assertEquals("\\\\?\\$volume/x", inKotlinxSpelling("\\\\?\\$volume\\x"))
        assertEquals("\\\\?\\$volume/", inKotlinxSpelling("\\\\?\\$volume\\"))
    }

    @Test
    fun `a path without the prefix keeps its names and is spelled with slashes`() {
        assertEquals("C:/Users/me", inKotlinxSpelling("C:\\Users\\me"))
        assertEquals("//server/share/x", inKotlinxSpelling("\\\\server\\share\\x"))
        assertEquals("../x/y", inKotlinxSpelling("..\\x\\y"))
    }

    @Test
    fun `the real path of a folder joined with a name is the real path of that file`() {
        val dir = newTempDir()
        try {
            val file = Path(dir, "a.txt").writeRaw("a")
            val folder = dir.realPath().assertSuccess()

            assertEquals(Path(folder, "a.txt"), file.realPath().assertSuccess())
        } finally {
            dir.deleteTree()
        }
    }
}
