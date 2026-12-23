package com.fromwau.kern.logger

import kotlin.test.Test
import kotlin.test.assertTrue

class NodeChildWebTest {
    @Test
    fun `a child that runs no test has failed`() {
        val child = runInChild("none", "NoSuchTest")
        assertTrue(child.hasFailed, child.output)
    }
}
