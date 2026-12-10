package com.fromwau.kern.ffm

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.ValueLayout.JAVA_INT
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class DowncallsJvmTest {
    private val closeDescriptor = FunctionDescriptor.of(JAVA_INT, JAVA_INT)

    @Test
    fun `a call made with the errno option leaves its errno in the state it is given`() {
        val close = libcHandle("close", closeDescriptor, CapturedErrno.OPTION)

        Arena.ofConfined().use { arena ->
            val state = CapturedErrno.allocate(arena)

            assertEquals(-1, close.invoke(state, -1) as Int)
            assertEquals(EBADF, CapturedErrno.of(state))
        }
    }

    @Test
    fun `a symbol the C library lacks is null or NoSuchElementException`() {
        assertNull(libcHandleOrNull(MISSING, closeDescriptor))
        assertFailsWith<NoSuchElementException> { libcHandle(MISSING, closeDescriptor) }
    }

    private companion object {
        const val EBADF = 9
        const val MISSING = "kern_no_such_symbol"
    }
}
