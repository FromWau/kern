package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import kotlin.test.Test
import kotlin.test.assertNull

class NodeAttributeHostTest {
    private fun neverLoaded(): NodeLibc? = error("node:ffi was loaded")

    @Test
    fun `a Node on a system that is not Linux does not load node ffi for attributes`() {
        listOf(HostOs.Apple.MacOs, HostOs.Windows, HostOs.Other, HostOs.Android).forEach { os ->
            assertNull(nodeAttributeCalls(os, "x64", ::neverLoaded))
        }
    }

    @Test
    fun `a Node on Linux on a CPU other than x64 or arm64 does not load node ffi for attributes`() {
        listOf("ia32", "riscv64", "ppc64", "s390x").forEach { arch ->
            assertNull(nodeAttributeCalls(HostOs.Linux, arch, ::neverLoaded))
        }
    }
}
