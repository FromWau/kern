package com.fromwau.kern.fs

import com.fromwau.kern.path.OsString
import com.fromwau.kern.text.InternalKernApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@OptIn(InternalKernApi::class)
class NodeFailurePrintTest {
    private val dir = newTempDir()
    private val shut = dir / "shut"

    @AfterTest
    fun cleanUp() {
        if (followedExists(shut)) setFilePermissions(shut, 0b111_000_000)
        dir.deleteTree()
    }

    @Test
    fun `a failed call on a name that is not UTF-8 prints the name once and escaped`() {
        // A Windows host holds no such name, so there is nothing to print.
        val name = OsString.fromEncodedBytesOrNull(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())) ?: return
        createDirectoriesRaw(shut)
        setFilePermissions(shut, 0)

        val printed = (shut / name).readText().toString()

        assertEquals(1, printed.split("caf\\xE9").size - 1, printed)
        assertFalse(Char(0xFFFD) in printed, printed)
    }
}
