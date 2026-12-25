package com.fromwau.kern.fs.coroutines

import com.fromwau.kern.fs.FileError
import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import com.fromwau.kern.host.hostOs
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.text.InternalKernApi
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

// The one fs-coroutines test CI runs on the JVM on Windows, where every other one needs a scratch folder fs cannot make.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `a watch reads the text on Linux and macOS and answers Unsupported NotLinux on any other system`() = runTest {
        val file = Path(dir.resolve("a.txt").apply { writeText("a") }.toString())

        val first = withTimeout(60.seconds) {
            file.textChanges(maxBytes = 1024, watch = Watch.Poll(1.seconds), dispatcher = Dispatchers.Unconfined).first()
        }

        val expected = when (hostOs) {
            HostOs.Linux, HostOs.Apple.MacOs -> Ok("a")
            else -> Err(FileError.Unsupported(file, NativeUnavailable.NotLinux))
        }
        assertEquals(expected, first)
    }
}
