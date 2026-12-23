package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals

class SymlinksTest {
    /** `GetFullPathNameW` as it reads a plain path that has nothing for it to change. */
    private val unchanged: (String) -> String? = { it }

    @Test
    fun `a verbatim drive path loses its prefix and keeps its backslashes`() {
        assertEquals("C:\\Users\\me", userSpelling("\\\\?\\C:\\Users\\me", unchanged))
    }

    @Test
    fun `a verbatim UNC path becomes a plain UNC path`() {
        assertEquals("\\\\server\\share\\x", userSpelling("\\\\?\\UNC\\server\\share\\x", unchanged))
    }

    @Test
    fun `a verbatim path that is neither a drive nor UNC is kept as read`() {
        val volume = "\\\\?\\Volume{01234567-89ab-cdef-0123-456789abcdef}"

        assertEquals("$volume\\x", userSpelling("$volume\\x", unchanged))
        assertEquals("$volume\\", userSpelling("$volume\\", unchanged))
    }

    @Test
    fun `a verbatim path that Windows would read differently without the prefix keeps it`() {
        val trailingDot = "\\\\?\\C:\\a."

        assertEquals(trailingDot, userSpelling(trailingDot) { "C:\\a" })
    }

    @Test
    fun `a verbatim path of 260 units or more with its NUL keeps its prefix`() {
        val fits = "\\\\?\\C:\\" + "a".repeat(252)
        val tooLong = fits + "a"

        assertEquals(fits.removePrefix("\\\\?\\"), userSpelling(fits, unchanged))
        assertEquals(tooLong, userSpelling(tooLong, unchanged))
    }

    @Test
    fun `a real path loses its prefix whatever its length`() {
        val long = "a".repeat(300)

        assertEquals("C:\\$long", plainSpelling("\\\\?\\C:\\$long", unchanged))
        assertEquals("\\\\server\\share\\$long", plainSpelling("\\\\?\\UNC\\server\\share\\$long", unchanged))
        assertEquals("\\\\?\\C:\\$long.", plainSpelling("\\\\?\\C:\\$long.") { "C:\\$long" })
    }

    @Test
    fun `a path without the prefix is kept as read with its slashes and backslashes`() {
        listOf("C:\\Users\\me", "\\\\server\\share\\x", "..\\x\\y", "sub/b.txt").forEach {
            assertEquals(it, userSpelling(it, unchanged))
        }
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
