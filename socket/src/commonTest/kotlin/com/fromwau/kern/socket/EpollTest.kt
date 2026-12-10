package com.fromwau.kern.socket

import kotlin.test.Test
import kotlin.test.assertEquals

/** The epoll bits both pollers ask for, and what both read back from them. */
class EpollTest {
    @Test
    fun `a reader asks for input and the peer hanging up and every arm is one-shot`() {
        val oneShot = EpollFlag.ONESHOT.bit

        assertEquals(0x1 or 0x2000 or oneShot, PollEvent(ID, readable = true, writable = false).wantedBits())
        assertEquals(0x4 or oneShot, PollEvent(ID, readable = false, writable = true).wantedBits())
        assertEquals(0x1 or 0x2000 or 0x4 or oneShot, PollEvent(ID, readable = true, writable = true).wantedBits())
        assertEquals(oneShot, PollEvent(ID, readable = false, writable = false).wantedBits())
    }

    @Test
    fun `input or the peer hanging up wakes the reader and output the writer`() {
        assertEquals(PollEvent(ID, readable = true, writable = false), pollEvent(ID, EpollFlag.IN.bit))
        assertEquals(PollEvent(ID, readable = true, writable = false), pollEvent(ID, EpollFlag.RDHUP.bit))
        assertEquals(PollEvent(ID, readable = false, writable = true), pollEvent(ID, EpollFlag.OUT.bit))
        assertEquals(PollEvent(ID, readable = false, writable = false), pollEvent(ID, 0))
    }

    @Test
    fun `an error or a hang-up wakes the reader and the writer`() {
        assertEquals(PollEvent(ID, readable = true, writable = true), pollEvent(ID, EpollFlag.ERR.bit))
        assertEquals(PollEvent(ID, readable = true, writable = true), pollEvent(ID, EpollFlag.HUP.bit))
    }

    private companion object {
        const val ID = 7L
    }
}
