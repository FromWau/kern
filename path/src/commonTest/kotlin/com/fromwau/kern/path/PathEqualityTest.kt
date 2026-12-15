package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertEquals

class PathEqualityTest {
    @Test
    fun `a Path finds its entry in a map under every spelling`() {
        val map = mapOf(posix("a/b") to 1)

        assertEquals(listOf(1, 1, 1, 1), listOf("a/b", "a//b", "a/b/", "a/./b").map { map[posix(it)] })
    }

    @Test
    fun `equal paths hash alike on both flavours`() {
        assertEquals(posix("a/b").hashCode(), posix("a//b/").hashCode())
        assertEquals(windows("C:\\x").hashCode(), windows("c:/x").hashCode())
    }

    @Test
    fun `a prefix name is a copy the path does not share`() {
        val path = windows("\\\\server\\share\\x")

        path.uncServer().units[0] = 'x'.code.toByte()

        assertEquals(OsString("server"), path.uncServer())
    }

    private fun Path.uncServer(): OsString = ((components()[0] as Component.Prefix).prefix as WindowsPrefix.Unc).server
}
