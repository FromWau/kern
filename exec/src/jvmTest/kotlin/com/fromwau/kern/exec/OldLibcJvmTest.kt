package com.fromwau.kern.exec

import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.result.Err
import java.lang.foreign.Linker
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

// Runs only where the C library lacks memfd_create, as glibc 2.26 in the release's libc matrix; skipped everywhere else.
class OldLibcJvmTest {
    @Test
    fun `a C library without memfd_create answers Unsupported OldLibc for a start`() {
        val lookup = Linker.nativeLinker().defaultLookup()
        assumeTrue(lookup.find("memfd_create").isEmpty, "this C library has memfd_create")

        val started = SystemStarter.start(Command(listOf("/bin/true")))

        assertEquals(Err(ExecError.Unsupported.Platform(NativeUnavailable.OldLibc)), started)
    }
}
