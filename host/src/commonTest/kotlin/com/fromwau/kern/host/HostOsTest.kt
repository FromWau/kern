package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals

class HostOsTest {
    @Test
    fun `every os name kern tells apart reads as the OS it names`() = assertEquals(
        listOf(
            HostOs.Apple.MacOs,
            HostOs.Apple.MacOs,
            HostOs.Windows,
            HostOs.Windows,
            HostOs.Linux,
            HostOs.Other,
            HostOs.Other,
        ),
        listOf("Mac OS X", "Darwin", "Windows 11", "Windows Server 2022", "Linux", "FreeBSD", null).map(HostOs::of),
    )

    @Test
    fun `every platform Node names reads as the OS it names`() = assertEquals(
        listOf(HostOs.Linux, HostOs.Apple.MacOs, HostOs.Windows, HostOs.Android, HostOs.Other, HostOs.Other),
        listOf("linux", "darwin", "win32", "android", "freebsd", "").map(HostOs::ofNodePlatform),
    )
}
