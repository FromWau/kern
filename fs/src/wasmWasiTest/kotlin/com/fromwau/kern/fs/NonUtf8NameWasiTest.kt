package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test

class NonUtf8NameWasiTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name not in UTF-8 round trips on the WASI of Node`() = nonUtf8RoundTrip(dir)
}
