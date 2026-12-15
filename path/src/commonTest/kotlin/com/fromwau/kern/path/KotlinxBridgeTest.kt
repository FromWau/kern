package com.fromwau.kern.path

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.io.files.Path as KotlinxPath

class KotlinxBridgeTest {
    @Test
    fun `a path that is text crosses to kotlinx-io and back`() {
        assertEquals(KotlinxPath("a/b.txt"), Path("a/b.txt").toKotlinxPathOrNull())
        assertEquals(Path("a/b.txt"), KotlinxPath("a/b.txt").toKernPath())
        assertEquals(KotlinxPath("C:\\a"), Path("C:\\a", Flavour.Windows).toKotlinxPathOrNull())
    }

    @Test
    fun `a path with no exact text cannot cross to kotlinx-io`() {
        val text = "x" + Char(0xD800) + "x"

        assertNull(Path(text, Flavour.Posix).toKotlinxPathOrNull())
        assertNull(Path(text, Flavour.Windows).toKotlinxPathOrNull())
    }
}
