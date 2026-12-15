package com.fromwau.kern.fs

import com.fromwau.kern.path.Path
import com.fromwau.kern.result.assertError
import com.fromwau.kern.result.assertSuccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.io.Buffer
import kotlinx.io.IOException

/** A whole-file read whose source fails to close, as a FUSE flush or an interrupted NFS close can. */
class ReadCloseTest {
    private val file = Path("notes.txt")

    @Test
    fun `a close that fails after the whole file was read still answers its bytes`() {
        val read = file.readOpened(CloseFails("all of it".encodeToByteArray()), maxBytes = null)

        assertEquals("all of it", read.assertSuccess().decodeToString())
    }

    @Test
    fun `a close that fails after a read within maxBytes still answers its bytes`() {
        val read = file.readOpened(CloseFails("all of it".encodeToByteArray()), maxBytes = 100)

        assertEquals("all of it", read.assertSuccess().decodeToString())
    }

    @Test
    fun `a close that fails after a file found too large still answers TooLarge`() {
        val read = file.readOpened(CloseFails("all of it".encodeToByteArray()), maxBytes = 3)

        read.assertError<FileError.TooLarge>()
    }

    /** A source handing over [content], whose close throws. */
    private class CloseFails(private val content: ByteArray) : FileSource {
        private var at = 0

        override fun readAtMostTo(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (at == content.size) return -1
            val end = minOf(content.size.toLong(), at + byteCount).toInt()
            sink.write(content, at, end)
            return (end - at).toLong().also { at = end }
        }

        override fun info(): FileInfo = throw IOException("not asked")

        override fun close() = throw IOException("Input/output error")
    }
}
