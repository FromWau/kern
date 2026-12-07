package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class HostJvmTest {
    @Test
    fun `every os name the modules looked for reads as the OS it names`() = assertEquals(
        listOf(HostOs.MacOs, HostOs.MacOs, HostOs.Windows, HostOs.Windows, HostOs.Linux, HostOs.Other, HostOs.Other),
        listOf("Mac OS X", "Darwin", "Windows 11", "Windows Server 2022", "Linux", "FreeBSD", null).map(HostOs::of),
    )

    @Test
    fun `this JVM is on the OS its os name names`() = assertEquals(HostOs.of(System.getProperty("os.name")), hostOs)

    @Test
    fun `only x86_64 and aarch64 Linux call libc as kern does`() = assertEquals(
        listOf(null, null, NativeUnavailable.NotLinux, NativeUnavailable.UnsupportedCpu),
        listOf(
            nativeUnavailable(HostOs.Linux, "amd64"),
            nativeUnavailable(HostOs.Linux, "aarch64"),
            nativeUnavailable(HostOs.MacOs, "aarch64"),
            nativeUnavailable(HostOs.Linux, "riscv64"),
        ),
    )

    @Test
    fun `os arch names the CPUs kern holds layouts for`() = assertEquals(
        listOf(LinuxCpu.X86_64, LinuxCpu.Aarch64, null, null),
        listOf("amd64", "aarch64", "riscv64", null).map(LinuxCpu::fromOrNull),
    )

    @Test
    fun `the effective user id is the one id -u answers`() {
        if (hostOs != HostOs.Linux) return
        val process = ProcessBuilder("id", "-u").start()
        val answer = process.inputStream.bufferedReader().readText().trim()
        check(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)) { "id -u did not end" }

        assertEquals(answer.toInt(), effectiveUserId)
    }
}
