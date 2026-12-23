package com.fromwau.kern.socket

import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class OwnedFdTest {
    private val ends = pipe()
    private val readEnd = ends.readEnd
    private val writeEnd = ends.writeEnd

    @AfterTest
    fun tearDown() {
        readEnd.close()
        writeEnd.close()
    }

    @Test
    fun `a copy writes into the same pipe after the original is closed`() {
        val copy = writeEnd.dup().assertSuccess()
        writeEnd.close()

        copy.use { it.writeAll("copy".encodeToByteArray()) }

        assertContentEquals("copy".encodeToByteArray(), readEnd.readExactly(4))
    }

    @Test
    fun `a copy is a descriptor of its own`() {
        writeEnd.dup().assertSuccess().use { copy -> assertNotEquals(writeEnd.number, copy.number) }
    }

    @Test
    fun `a copy is closed on exec`() {
        writeEnd.dup().assertSuccess().use { copy -> assertTrue(isCloseOnExec(copy.number)) }
    }

    @Test
    fun `a closed descriptor gives no copy`() {
        writeEnd.close()

        assertEquals(SocketError.Closed, writeEnd.dup().errorOrNull())
    }
}
