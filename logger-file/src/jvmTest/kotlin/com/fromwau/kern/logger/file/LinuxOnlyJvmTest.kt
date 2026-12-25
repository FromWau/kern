package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The one logger-file test CI runs on the JVM on Windows, where kern:fs opens no file.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a write lands on Linux and macOS and is dropped as Unsupported NotLinux on any other system`() {
        val file = Path(dir.resolve("app.log").toString())
        val sink = FileSink(file)

        val written = sink.write(entry, SinkConfig())
        val _ = sink.close()

        val expected = when (hostOs) {
            HostOs.Linux, HostOs.Apple.MacOs -> Ok(Unit)
            else -> Err(SinkError.Dropped(FileError.Unsupported(file, NativeUnavailable.NotLinux)))
        }
        assertEquals(expected, written)
    }
}
