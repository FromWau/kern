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
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The one logger-file test CI runs on the JVM off Linux, where kern:fs opens no file.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    @Test
    fun `a write lands on Linux and is dropped as Unsupported NotLinux on any other system`() {
        val file = Path(dir, "app.log")
        val sink = FileSink(file)

        val written = sink.write(entry, SinkConfig())
        val _ = sink.close()

        val expected = when (hostOs) {
            HostOs.Linux -> Ok(Unit)
            else -> Err(SinkError.Dropped(FileError.Unsupported(file, NativeUnavailable.NotLinux)))
        }
        assertEquals(expected, written)
    }
}
