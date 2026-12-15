package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WasiGateTest {
    @Test
    fun `no preopen at all answers Unsupported Wasi`() {
        val path = Path("/tmp/kern-wasi/a.txt")
        assertEquals(FileError.Unsupported(path, NativeUnavailable.Wasi), unsupportedFor(emptyList(), path))
    }

    @Test
    fun `a path under no preopen is NotFound`() {
        val path = Path("/elsewhere/a.txt")
        assertEquals(Err(FileError.NotFound(path)), path.info())
    }

    @Test
    fun `the gate lets a pre-opened path through`() {
        assertNull(unsupportedHere(Path("/tmp/kern-wasi/a.txt")))
    }
}
