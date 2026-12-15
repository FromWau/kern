package com.fromwau.kern.path

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.readBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals

@OptIn(ExperimentalForeignApi::class)
class CPathsTest {
    @Test
    fun `a C path is the units and one NUL`() {
        val path = Path("a/./b")
        val read = memScoped { cPath(path).readBytes(6) }

        assertContentEquals(path.toCBytesOrNull(), read)
    }

    @Test
    fun `a C name keeps bytes outside UTF-8 and ends in one NUL`() {
        val units = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())
        val read = memScoped { cName(OsString.fromSystemBytes(units)).readBytes(5) }

        assertContentEquals(units + 0, read)
    }
}
