package com.fromwau.kern.logger

import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class CountWithoutRoomJvmTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() = logger.removeAll()

    @Test
    fun `log calls that fail without room on several threads at once are all counted`() {
        val installed = logger.addOrFail(Recorder())

        val threads = List(8) { thread { repeat(50_000) { installed.countWithoutRoom() } } }
        threads.forEach { it.join() }

        assertEquals(400_000, installed.health.value.dropped)
    }
}
