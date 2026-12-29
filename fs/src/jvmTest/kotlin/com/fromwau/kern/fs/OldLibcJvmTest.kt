package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Result
import java.lang.foreign.Linker
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue

// Runs only where Linux's C library lacks statx, as glibc 2.26 in the release's libc matrix; skipped everywhere else.
class OldLibcJvmTest {
    // java.nio, not kern: every kern file call answers Unsupported here.
    private val dir = Files.createTempDirectory("kern-old-libc")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a C library without statx answers Unsupported OldLibc for a read`() {
        assumeTrue(hostOs == HostOs.Linux, "only Linux has statx")
        assumeTrue(Linker.nativeLinker().defaultLookup().find("statx").isEmpty, "this C library has statx")
        val file = dir.resolve("a.txt").apply { writeText("a") }
        val path = Path(file.toString())

        val unsupported = Result.Error(FileError.Unsupported(path, NativeUnavailable.OldLibc))
        assertEquals(unsupported, path.readText())
        assertEquals(unsupported, path.info())
    }
}
