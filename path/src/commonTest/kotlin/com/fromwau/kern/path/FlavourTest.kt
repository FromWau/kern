package com.fromwau.kern.path

import com.fromwau.kern.host.HostOs
import com.fromwau.kern.host.hostOs
import kotlin.test.Test
import kotlin.test.assertEquals

class FlavourTest {
    @Test
    fun `the host flavour is Windows exactly on a Windows host`() =
        assertEquals(hostOs == HostOs.Windows, hostFlavour == Flavour.Windows)
}
