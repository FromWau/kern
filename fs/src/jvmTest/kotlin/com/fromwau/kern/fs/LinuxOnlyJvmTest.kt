package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The one fs test CI runs on the JVM on Windows, where every other fs test needs a scratch folder fs cannot make.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a read answers the text on Linux and macOS and Unsupported NotLinux on any other system`() {
        val file = Path(dir.resolve("a.txt").apply { writeText("a") }.toString())

        val expected = when (hostOs) {
            HostOs.Linux, HostOs.Apple.MacOs -> Ok("a")
            else -> Err(FileError.Unsupported(file, NativeUnavailable.NotLinux))
        }
        assertEquals(expected, file.readText())
    }
}
