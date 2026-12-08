package com.fromwau.kern.exec

import com.fromwau.kern.host.NativeUnavailable
import kotlin.test.Test
import kotlin.test.assertEquals

class JvmSupportTest {
    @Test
    fun `x86_64 Linux starts children`() = assertEquals(null, unsupportedSystem("Linux", "amd64"))

    @Test
    fun `other systems and CPUs say why they start nothing`() = assertEquals(
        listOf(
            NativeUnavailable.NotLinux,
            NativeUnavailable.NotLinux,
            NativeUnavailable.UnsupportedCpu,
            NativeUnavailable.UnsupportedCpu,
        ),
        listOf(
            unsupportedSystem("Mac OS X", "aarch64"),
            unsupportedSystem("Windows 11", "amd64"),
            unsupportedSystem("Linux", "aarch64"),
            unsupportedSystem("Linux", "riscv64"),
        ),
    )

    @Test
    fun `a refusal of native access is NativeAccessDenied`() = assertEquals(
        NativeUnavailable.NativeAccessDenied,
        nativeAccessRefusal { throw IllegalCallerException() },
    )
}
