package com.fromwau.kern.env

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.OsString
import com.fromwau.kern.path.fromSystemBytes
import kotlin.test.Test
import kotlin.test.assertEquals

class SplitPathsTest {
    private fun names(vararg names: String): List<OsString> = names.map(::OsString)

    @Test
    fun `a POSIX list is cut at each colon and an empty entry stays`() {
        assertEquals(names("/bin", "", "usr/bin", ""), splitPaths(OsString("/bin::usr/bin:"), Flavour.Posix))
    }

    @Test
    fun `a POSIX entry keeps bytes that are not UTF-8`() {
        val folder = "/opt/caf".encodeToByteArray() + 0xE9.toByte()
        val list = OsString.fromSystemBytes(folder + ":/bin".encodeToByteArray())

        assertEquals(listOf(OsString.fromSystemBytes(folder), OsString("/bin")), splitPaths(list, Flavour.Posix))
    }

    @Test
    fun `a Windows list is cut at each semicolon outside quotes and the quotes are dropped`() {
        val list = OsString("C:\\a;\"C:\\b;c\";;C:\\d\"e\"")

        assertEquals(names("C:\\a", "C:\\b;c", "", "C:\\de"), splitPaths(list, Flavour.Windows))
    }

    @Test
    fun `a Windows list keeps a colon and a POSIX list a semicolon`() {
        assertEquals(names("C:\\a"), splitPaths(OsString("C:\\a"), Flavour.Windows))
        assertEquals(names("a;b"), splitPaths(OsString("a;b"), Flavour.Posix))
    }

    @Test
    fun `an empty list is one empty entry`() {
        assertEquals(names(""), splitPaths(OsString(""), Flavour.Posix))
    }
}
