package com.fromwau.kern.fs

import com.fromwau.kern.host.NativeUnavailable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.files.Path

class WasiGateTest {
    private val path = Path("/tmp/kern-wasi/a.txt")

    @Test
    fun `every call answers Unsupported Wasi`() {
        val answers = answersOf(everyResultCall(path, other = Path("/tmp/kern-wasi/b.txt")))
        assertEquals(emptyMap(), notUnsupported(answers, NativeUnavailable.Wasi))
    }

    @Test
    fun `the calls with no error channel answer as for a path that cannot be looked up`() {
        assertEquals(plainAnswersWithoutFiles(path), answersOf(everyPlainCall(path)))
    }
}
