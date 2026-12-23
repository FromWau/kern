package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class TakesTest {
    private val logger = testLogger()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    private fun TaggedLogger.taken(): List<LogLevel> = LogLevel.entries.filter { takes(it) }

    @Test
    fun `a level is taken when some sink takes it`() {
        val _ = logger.addOrFail(TestSink("errors"), SinkConfig(LogLevel.ERROR))
        val _ = logger.addOrFail(TestSink("warnings"), SinkConfig(LogLevel.WARN))

        assertEquals(listOf(LogLevel.WARN, LogLevel.ERROR, LogLevel.WTF), logger.tag("app").taken())
    }

    @Test
    fun `no level is taken without a sink or with every sink at OFF`() {
        assertEquals(emptyList(), logger.tag("app").taken())

        val _ = logger.addOrFail(TestSink(), SinkConfig(LogLevel.OFF))
        assertEquals(emptyList(), logger.tag("app").taken())
    }

    @Test
    fun `the tags of a sink decide for the tag of the logger`() {
        val _ = logger.addOrFail(
            TestSink(),
            SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG, "db" to LogLevel.WTF)),
        )

        assertTrue(logger.tag("net.http").takes(LogLevel.DEBUG))
        assertFalse(logger.tag("app").takes(LogLevel.DEBUG))
        assertFalse(logger.tag("db").takes(LogLevel.ERROR))
    }

    @Test
    fun `a changed config shows at the next call`() {
        val sink = TestSink()
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        val log = logger.tag("net")
        assertFalse(log.takes(LogLevel.DEBUG))

        logger.configureOrFail(sink) { it.copy(tags = mapOf("net" to LogLevel.DEBUG)) }

        assertTrue(log.takes(LogLevel.DEBUG))
    }

    @Test
    fun `a hold takes every level but OFF until it ends`() = runTest {
        val _ = logger.addOrFail(TestSink(), SinkConfig(LogLevel.ERROR))
        logger.holdUntilConfigured()

        assertEquals(LogLevel.entries - LogLevel.OFF, logger.tag("app").taken())

        val _ = logger.awaitFlushed()
        assertEquals(listOf(LogLevel.ERROR, LogLevel.WTF), logger.tag("app").taken())
    }

    @Test
    fun `a closed logger answers as before since its sinks take the next entry`() = runTest {
        val _ = logger.addOrFail(TestSink(), SinkConfig(LogLevel.ERROR))

        val _ = logger.awaitClosed()

        assertEquals(listOf(LogLevel.ERROR, LogLevel.WTF), logger.tag("app").taken())
    }

    @Test
    fun `asking runs no fields block`() {
        val _ = logger.addOrFail(TestSink())
        var runs = 0
        val log = logger.tag("app").fields { mapOf("run" to ++runs) }

        assertTrue(log.takes(LogLevel.ERROR))
        assertEquals(0, runs)
    }
}
