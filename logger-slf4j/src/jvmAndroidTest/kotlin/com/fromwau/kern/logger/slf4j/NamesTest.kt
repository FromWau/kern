package com.fromwau.kern.logger.slf4j

import com.fromwau.kern.logger.LogLevel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.slf4j.Logger
import org.slf4j.LoggerFactory

class NamesTest {
    private class Nested

    @AfterTest
    fun cleanup() = removeSinks()

    private fun tagsOf(vararg loggers: Logger): List<String> {
        val sink = onlySink()
        loggers.forEach { it.info("hi") }
        return sink.written().map { it.tag }
    }

    @Test
    fun `the tag is the name of the logger as given`() {
        assertEquals(
            listOf(
                "com.fromwau.kern.logger.slf4j.NamesTest",
                "com.fromwau.kern.logger.slf4j.NamesTest\$Nested",
                "plain",
                Logger.ROOT_LOGGER_NAME,
                "",
            ),
            tagsOf(
                LoggerFactory.getLogger(NamesTest::class.java),
                LoggerFactory.getLogger(Nested::class.java),
                LoggerFactory.getLogger("plain"),
                LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME),
                LoggerFactory.getLogger(""),
            ),
        )
    }

    @Test
    fun `a package covers its nested classes and a class does not cover those inside it`() {
        val pkg = "com.fromwau.kern.logger.slf4j"
        val nested = LoggerFactory.getLogger(Nested::class.java)

        val _ = onlySink(LogLevel.INFO, tags = mapOf(pkg to LogLevel.DEBUG))
        assertTrue(nested.isDebugEnabled)

        val _ = onlySink(LogLevel.INFO, tags = mapOf("$pkg.NamesTest" to LogLevel.DEBUG))
        assertFalse(nested.isDebugEnabled)

        val _ = onlySink(LogLevel.INFO, tags = mapOf("$pkg.NamesTest\$Nested" to LogLevel.DEBUG))
        assertTrue(nested.isDebugEnabled)
    }

    @Test
    fun `the root logger sets no level for the others`() {
        val _ = onlySink(LogLevel.INFO, tags = mapOf(Logger.ROOT_LOGGER_NAME to LogLevel.DEBUG))

        assertTrue(LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME).isDebugEnabled)
        assertFalse(LoggerFactory.getLogger("plain").isDebugEnabled)
    }

    @Test
    fun `one name gives one logger`() {
        assertSame(LoggerFactory.getLogger("same"), LoggerFactory.getLogger("same"))
        assertEquals("same", LoggerFactory.getLogger("same").name)
    }

    @Test
    fun `a logger in a serialized object comes back as the logger of its name`() {
        val logger = LoggerFactory.getLogger("serialized")
        val bytes = ByteArrayOutputStream().also { ObjectOutputStream(it).writeObject(logger) }.toByteArray()

        assertSame(logger, ObjectInputStream(ByteArrayInputStream(bytes)).readObject())
    }
}
