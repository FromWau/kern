package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.Log
import com.fromwau.kern.logger.LogLevel
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.slf4j.MarkerFactory
import org.slf4j.event.Level

class LevelsTest {
    private val log = LoggerFactory.getLogger("app.Service")

    private fun Logger.enabled(): List<Level> = Level.entries.filter { isEnabledForLevel(it) }.sorted()

    @AfterTest
    fun cleanup() = removeSinks()

    @Test
    fun `each SLF4J level arrives as the kern level of its name and TRACE as VERBOSE`() {
        val sink = onlySink()

        log.trace("t")
        log.debug("d")
        log.info("i")
        log.warn("w")
        log.error("e")

        assertEquals(
            listOf(
                "t" to LogLevel.VERBOSE,
                "d" to LogLevel.DEBUG,
                "i" to LogLevel.INFO,
                "w" to LogLevel.WARN,
                "e" to LogLevel.ERROR,
            ),
            sink.written().map { it.message to it.level },
        )
    }

    @Test
    fun `the fluent API logs at the same levels`() {
        val sink = onlySink()

        Level.entries.forEach { log.atLevel(it).log(it.name) }

        assertEquals(
            mapOf(
                "TRACE" to LogLevel.VERBOSE,
                "DEBUG" to LogLevel.DEBUG,
                "INFO" to LogLevel.INFO,
                "WARN" to LogLevel.WARN,
                "ERROR" to LogLevel.ERROR,
            ),
            sink.written().associate { it.message to it.level },
        )
    }

    @Test
    fun `a level is enabled exactly when a sink takes it`() {
        val enabled = LogLevel.entries.associateWith { level ->
            val _ = onlySink(level)
            log.enabled()
        }

        assertEquals(
            mapOf(
                LogLevel.VERBOSE to listOf(Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG, Level.TRACE),
                LogLevel.DEBUG to listOf(Level.ERROR, Level.WARN, Level.INFO, Level.DEBUG),
                LogLevel.INFO to listOf(Level.ERROR, Level.WARN, Level.INFO),
                LogLevel.WARN to listOf(Level.ERROR, Level.WARN),
                LogLevel.ERROR to listOf(Level.ERROR),
                LogLevel.WTF to emptyList(),
                LogLevel.OFF to emptyList(),
            ),
            enabled,
        )
    }

    @Test
    fun `the tags of a sink decide by the name of the logger`() {
        val _ = onlySink(LogLevel.INFO, tags = mapOf("app" to LogLevel.DEBUG, "app.db" to LogLevel.ERROR))

        assertTrue(LoggerFactory.getLogger("app.Service").isDebugEnabled)
        assertFalse(LoggerFactory.getLogger("app.db.Pool").isWarnEnabled)
        assertFalse(LoggerFactory.getLogger("apple").isDebugEnabled)
    }

    @Test
    fun `a config changed later counts for a logger made before`() {
        val _ = onlySink(LogLevel.ERROR)
        val logger = LoggerFactory.getLogger("made.before")
        assertFalse(logger.isInfoEnabled)

        val sink = onlySink(LogLevel.INFO)

        assertTrue(logger.isInfoEnabled)
        logger.info("taken")
        assertEquals(listOf("taken"), sink.written().map { it.message })
    }

    @Test
    fun `every level is enabled during a hold and the config at its end decides`() {
        val sink = onlySink(LogLevel.INFO)
        Log.holdUntilConfigured()

        assertTrue(log.isTraceEnabled)
        log.trace("t")
        log.info("i")

        assertEquals(listOf("i"), sink.written().map { it.message })
        assertFalse(log.isTraceEnabled)
    }

    @Test
    fun `a marker changes no level`() {
        val marker = MarkerFactory.getMarker("AUDIT")
        val _ = onlySink(LogLevel.INFO)

        assertTrue(log.isInfoEnabled(marker))
        assertFalse(log.isDebugEnabled(marker))
    }

    @Test
    fun `a message no sink takes is never formatted`() {
        val sink = onlySink(LogLevel.INFO)
        var reads = 0
        val argument = object {
            override fun toString(): String = "read ${++reads}"
        }

        log.debug("value {}", argument)
        log.atDebug().addArgument { argument.toString() }.log("value {}")
        log.info("value {}", argument)

        assertEquals(listOf("value read 1"), sink.written().map { it.message })
        assertEquals(1, reads)
    }
}
