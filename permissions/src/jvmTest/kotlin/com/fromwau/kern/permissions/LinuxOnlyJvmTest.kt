package com.fromwau.kern.permissions

import com.fromwau.kern.dirs.AppDirs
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

// The one permissions test CI runs on the JVM on Windows, where the record lives in a file kern:fs cannot write.
@OptIn(InternalKernApi::class)
class LinuxOnlyJvmTest {
    // java.nio, not kern: on Windows every kern file call answers Unsupported.
    private val dir = Files.createTempDirectory("kern-linux-only")

    @AfterTest
    fun cleanUp() {
        val _ = dir.toFile().deleteRecursively()
    }

    @Test
    fun `forget writes the record on Linux and macOS and answers Unsupported NotLinux on any other system`() {
        val root = Path(dir.toString())
        val dirs = AppDirs(
            config = root / "config",
            data = root / "data",
            state = root / "state",
            cache = root / "cache",
            temp = root / "temp",
        )
        val permissions = SystemPermissions(dirs, ask = { Consent.Deny })

        val expected = when (hostOs) {
            HostOs.Linux, HostOs.Apple.MacOs -> Ok(Unit)
            else -> Err(FileError.Unsupported(dirs.config / "permissions.json", NativeUnavailable.NotLinux))
        }
        assertEquals(expected, permissions.forget(Permission.Camera))
    }
}
