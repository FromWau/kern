package com.fromwau.kern.crash.screen

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// CI runs this on the JVM on Windows in place of the tests that save a report, which kern:fs cannot do there.
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a report is kept on Linux and macOS and save is false on any other system`() {
        val store = FileReportStore(Path(dir.toString()))
        val hasFiles = hostOs == HostOs.Linux || hostOs == HostOs.Apple.MacOs

        assertEquals(hasFiles, store.save(someReport()))
        assertEquals(if (hasFiles) someReport() else null, store.load())
    }
}
