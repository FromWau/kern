@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.fs

import com.fromwau.kern.host.HostOs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NodeFileInfoTest {
    private val regular644 = statsOfMode(0x81A4)

    @Test
    fun `Node on Windows reports no permissions as Windows native does`() {
        assertNull(regular644.toFileInfo(HostOs.Windows).permissions)
    }

    @Test
    fun `Node on Linux or macOS reports the permission bits of the mode`() {
        assertEquals(Permissions(0b110_100_100), regular644.toFileInfo(HostOs.Linux).permissions)
        assertEquals(Permissions(0b110_100_100), regular644.toFileInfo(HostOs.Apple.MacOs).permissions)
    }
}

private fun statsOfMode(mode: Int): NodeStats = js(
    "({ dev: BigInt(1), ino: BigInt(2), mode: BigInt(mode), nlink: BigInt(1), uid: BigInt(0), gid: BigInt(0), " +
        "size: BigInt(0), mtimeNs: BigInt(0), ctimeNs: BigInt(0) })",
)
