package com.fromwau.kern.fs

import kotlin.test.AfterTest
import kotlin.test.Test

class NonUtf8NameAndroidTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a name not in UTF-8 round trips on Android`() = nonUtf8RoundTrip(dir)
}
