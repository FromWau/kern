package com.fromwau.kern.fs

import com.fromwau.kern.host.Errno
import com.fromwau.kern.path.OsString
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.test.support.linuxNumber
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_SHORT
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

class FolderListingJvmTest {
    private val dir = newTempDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteTree()
    }

    // 500 entries of over 200 bytes each are many times one read's buffer.
    private fun manyLongNames(): Set<String> = (0 until 500).map { "$it-" + "x".repeat(200) }.toSet()

    @Test
    fun `a folder of more entries than one read holds lists every one`() {
        val names = manyLongNames()
        for (name in names) (dir / name).writeRaw("")

        assertEquals(names, dir.list().assertSuccess().map { it.nameOrEmpty().toString() }.toSet())
    }

    @Test
    fun `a held folder of more entries than one read lists every one`() {
        val names = manyLongNames()
        for (name in names) (dir / name).writeRaw("")

        assertEquals(names.map(::OsString).toSet(), holdFolder(dir).use { it.list() }.toSet())
    }

    @Test
    fun `a held folder lists the same names twice`() {
        for (name in listOf("a", "b")) (dir / name).writeRaw("")

        holdFolder(dir).use { held ->
            assertEquals(osNames("a", "b").toSet(), held.list().toSet())
            assertEquals(osNames("a", "b").toSet(), held.list().toSet())
        }
    }

    @Test
    fun `a name of the longest length a folder allows lists whole`() {
        val longest = "n".repeat(255)
        (dir / longest).writeRaw("")

        assertEquals(listOf(longest), dir.list().assertSuccess().map { it.nameOrEmpty().toString() })
    }

    /**
     * A stream over a fake getdents64 that writes each of [batches] as `linux_dirent64` records, one batch a read,
     * then answers [last]; [errno] answers its errno.
     */
    private fun fakeStream(
        batches: List<List<String>>,
        last: Long,
        errno: () -> Int,
    ): FolderStream {
        val left = ArrayDeque(batches)
        return FolderStream(
            fd = -1,
            Arena.ofConfined(),
            fill = { buffer -> left.removeFirstOrNull()?.let { buffer.writeRecords(it) } ?: last },
            errno = errno,
        )
    }

    private fun MemorySegment.writeRecords(names: List<String>): Long {
        var at = 0L
        for (name in names) {
            val bytes = name.encodeToByteArray()
            val length = (RECORD_NAME + bytes.size + 1 + 7) / 8 * 8
            set(JAVA_SHORT, at + RECORD_LENGTH, length.toShort())
            MemorySegment.copy(bytes, 0, this, JAVA_BYTE, at + RECORD_NAME, bytes.size)
            set(JAVA_BYTE, at + RECORD_NAME + bytes.size, 0)
            at += length
        }
        return at
    }

    private fun FolderStream.names(): List<OsString> =
        use { stream -> folderNames(read = stream::read, failure = { IllegalStateException("errno $it") }) }

    @Test
    fun `the end of a folder is told by the read alone without errno`() {
        val stream = fakeStream(listOf(listOf(".", "a"), listOf("..", "b")), last = 0L) {
            fail("errno read at the end")
        }

        assertEquals(osNames("a", "b"), stream.names())
    }

    @Test
    fun `a read a signal interrupted is made again`() {
        val answers = ArrayDeque(listOf(-1L, -1L))
        val left = ArrayDeque(listOf(listOf("a", "b")))
        val stream = FolderStream(
            fd = -1,
            Arena.ofConfined(),
            fill = { buffer ->
                answers.removeFirstOrNull() ?: left.removeFirstOrNull()?.let { buffer.writeRecords(it) } ?: 0L
            },
            errno = { Errno.EINTR.linuxNumber },
        )

        assertEquals(osNames("a", "b"), stream.names())
    }

    @Test
    fun `a failed read answers the errno that read left`() {
        val stream = fakeStream(listOf(listOf("a")), last = -1L) { Errno.EIO.linuxNumber }

        val failed = assertFailsWith<IllegalStateException> { stream.names() }

        assertEquals("errno ${Errno.EIO.linuxNumber}", failed.message)
    }
}

private const val RECORD_LENGTH = 16L
private const val RECORD_NAME = 19
