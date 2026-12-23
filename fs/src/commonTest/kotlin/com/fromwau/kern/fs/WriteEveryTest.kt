package com.fromwau.kern.fs

import com.fromwau.kern.host.SystemCause
import com.fromwau.kern.path.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class WriteEveryTest {
    private val path = Path("a")

    @Test
    fun `short writes go on from where the last one stopped until every byte is in`() {
        val asked = mutableListOf<WriteAsked>()

        val unwritten = writeEvery(
            5,
            path,
            writeOnce = { offset, left ->
                asked += WriteAsked(offset, left)
                2L
            },
            failed = { null },
        )

        assertNull(unwritten)
        assertEquals(listOf(WriteAsked(0, 5), WriteAsked(2, 3), WriteAsked(4, 1)), asked)
    }

    @Test
    fun `a failure asked to be retried writes again from the same offset`() {
        val results = ArrayDeque(listOf(-1L, 3L))
        val asked = mutableListOf<Int>()

        val unwritten = writeEvery(
            3,
            path,
            writeOnce = { offset, _ ->
                asked += offset
                results.removeFirst()
            },
            failed = { null },
        )

        assertNull(unwritten)
        assertEquals(listOf(0, 0), asked)
    }

    @Test
    fun `a failure answers the bytes written before it and why`() {
        val results = ArrayDeque(listOf(2L, -1L))
        val why = Exception("refused")

        val unwritten = writeEvery(5, path, writeOnce = { _, _ -> results.removeFirst() }, failed = { why })

        assertNotNull(unwritten)
        assertEquals(2L, unwritten.written)
        assertSame(why, unwritten.failure)
    }

    @Test
    fun `a write that takes none of what is left fails for WriteZero instead of trying again`() {
        val results = ArrayDeque(listOf(1L, 0L))

        val unwritten = writeEvery(3, path, writeOnce = { _, _ -> results.removeFirst() }, failed = { null })

        assertNotNull(unwritten)
        assertEquals(1L, unwritten.written)
        assertEquals(SystemCause.WriteZero, unwritten.failure.ioCause())
        assertEquals("$path: wrote none of the 2 bytes left", unwritten.failure.message)
    }

    @Test
    fun `nothing to write calls nothing`() {
        assertNull(writeEvery(0, path, writeOnce = { _, _ -> error("asked to write nothing") }, failed = { null }))
    }
}

private data class WriteAsked(val offset: Int, val left: Int)
