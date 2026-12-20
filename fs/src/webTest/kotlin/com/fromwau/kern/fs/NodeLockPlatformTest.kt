package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.NativeUnavailable
import kotlin.test.Test
import kotlin.test.assertEquals

class NodeLockPlatformTest {
    @Test
    fun `a Node on a system that is not Linux, macOS or Windows takes no lock`() {
        assertEquals(NativeUnavailable.NodeOnOtherSystem, nodeLockUnavailable(HostOs.Other))
        assertEquals(NativeUnavailable.NodeOnOtherSystem, nodeLockUnavailable(HostOs.Android))
    }

    @Test
    fun `a Node on Linux or macOS defers to the node ffi check`() {
        val injected = NativeUnavailable.FfiDenied
        assertEquals(injected, nodeLockUnavailable(HostOs.Linux) { injected })
        assertEquals(injected, nodeLockUnavailable(HostOs.Apple.MacOs) { injected })
    }

    @Test
    fun `a Node on Windows takes no lock`() {
        assertEquals(NativeUnavailable.NodeOnWindows, nodeLockUnavailable(HostOs.Windows))
    }
}
