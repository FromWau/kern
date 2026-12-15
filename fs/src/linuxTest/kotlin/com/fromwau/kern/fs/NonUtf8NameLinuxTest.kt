package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test

class NonUtf8NameLinuxTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name not in UTF-8 round trips on linuxX64`() = nonUtf8RoundTrip(dir)
}
