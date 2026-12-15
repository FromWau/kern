package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertEquals

class PathFactoryTest {
    @Test
    fun `parts fold with div so an absolute part replaces`() {
        assertEquals(Path("a/b/c"), Path("a", "b", "c"))
        assertEquals(Path("/c"), Path("a", "b", "/c"))
        assertEquals(Path("a/b"), Path(Path("a"), "b"))
    }

    @Test
    fun `a single text resolves to the one argument factory`() =
        assertEquals(OsString("a//b"), Path("a//b").toOsString())
}
