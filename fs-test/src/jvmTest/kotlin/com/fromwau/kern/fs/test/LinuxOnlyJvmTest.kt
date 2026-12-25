package com.fromwau.kern.fs.test

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The one fs-test test CI runs on the JVM on Windows, where every other one needs a scratch folder fs cannot make.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a symlink is made on Linux and macOS and answers Unsupported NotLinux on any other system`() {
        val link = Path(dir.resolve("link").toString())

        val expected = when (hostOs) {
            HostOs.Linux, HostOs.Apple.MacOs -> Ok(Unit)
            else -> Err(FileError.Unsupported(link, NativeUnavailable.NotLinux))
        }
        assertEquals(expected, link.symlinkTo(Path("a.txt")))
    }
}
