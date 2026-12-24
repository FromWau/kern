@file:OptIn(ExperimentalWasmJsInterop::class)

package com.fromwau.kern.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class HostBrowserTest {
    @Test
    fun `a browser is not Node and has no Node modules`() {
        assertFalse(isNode())
        assertNull(nodeModuleOrNull("fs"))
    }

    @Test
    fun `a browser names no system no user and no error numbers`() {
        assertEquals(HostOs.Other, hostOs)
        assertNull(effectiveUserId)
        assertEquals(emptyList(), Errno.entries.mapNotNull { it.valueHere() })
    }
}
