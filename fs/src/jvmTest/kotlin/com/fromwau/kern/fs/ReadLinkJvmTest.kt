package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ReadLinkJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() = dir.deleteTree()

    @Test
    fun `a target that fills the buffer may be cut short and fails as native does`() {
        val link = (dir / "link").also { check(createLink(it, Path("abcdef")) == null) }

        val failure = assertFailsWith<OsCallFailure> { FfmFiles.calls().readLinkTarget(link, bufferBytes = 6) }

        assertEquals(SystemCause.Other, failure.ioCause)
    }
}
