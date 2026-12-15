package com.fromwau.kern.dirs

import com.fromwau.kern.path.Flavour
import com.fromwau.kern.path.Path
import com.fromwau.kern.path.encodedBytes
import com.fromwau.kern.path.hostFlavour
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AsRootTest {
    @Test
    fun `a root holding a lone surrogate keeps it`() {
        val home = (if (hostFlavour == Flavour.Windows) "C:\\Users\\caf" else "/home/caf") + Char(0xD800)

        assertEquals(Path(home), Path(home).asRoot())
    }

    @Test
    fun `a Windows profile folder holding a lone surrogate keeps its units`() {
        val profile = Path("C:\\Users\\caf" + Char(0xD800), Flavour.Windows)

        assertContentEquals(profile.encodedBytes(), profile.asRoot()?.encodedBytes())
    }

    @Test
    fun `a relative path or one holding a NUL is no root`() {
        assertNull(Path("home/me").asRoot())
        assertNull(Path("/home/me" + Char(0)).asRoot())
    }
}
