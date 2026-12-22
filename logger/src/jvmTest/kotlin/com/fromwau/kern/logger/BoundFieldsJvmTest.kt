package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue

class BoundFieldsJvmTest {
    private val reports = mutableListOf<String>()
    private val logger = testLogger(reports)

    @AfterTest
    fun cleanup() {
        val _ = Thread.interrupted()
        logger.removeAll()
    }

    @Test
    fun `an interrupt that ends a fields block stays set`() {
        val _ = logger.addOrFail(TestSink())
        val log = logger.tag("app").fields {
            Thread.sleep(10_000)
            emptyMap()
        }

        Thread.currentThread().interrupt()
        log.i { "entry" }

        assertTrue(Thread.interrupted(), "the thread's interrupt was cleared")
    }
}
