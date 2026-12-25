package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class FilesUnavailableJvmTest {
    @Test
    fun `files are there on Linux and macOS for both CPUs as a JVM names them`() {
        assertNull(filesUnavailable(HostOs.Linux, "amd64"))
        assertNull(filesUnavailable(HostOs.Linux, "aarch64"))
        assertNull(filesUnavailable(HostOs.Apple.MacOs, "x86_64"))
        assertNull(filesUnavailable(HostOs.Apple.MacOs, "aarch64"))
    }

    @Test
    fun `files are not there on any other CPU or system`() {
        assertEquals(NativeUnavailable.UnsupportedCpu, filesUnavailable(HostOs.Linux, "riscv64"))
        assertEquals(NativeUnavailable.UnsupportedCpu, filesUnavailable(HostOs.Apple.MacOs, "ppc"))
        assertEquals(NativeUnavailable.NotLinux, filesUnavailable(HostOs.Windows, "amd64"))
    }
}
