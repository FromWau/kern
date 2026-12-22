package com.fromwau.kern.logger

import com.fromwau.kern.logger.test.TestSink
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.assertSuccess
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.test.runTest

class TagLevelsTest {
    private val logger = testLogger()
    private val sink = TestSink()

    @AfterTest
    fun cleanup() {
        logger.removeAll()
    }

    /** The tags of [tags] whose entry at [level] reaches a sink set to [config]. */
    private suspend fun reaching(
        config: SinkConfig,
        level: LogLevel,
        vararg tags: String,
    ): List<String> {
        val _ = logger.addOrFail(sink, config)
        tags.forEach { tag -> logger.log(tag, level) { "entry" } }
        val _ = logger.awaitFlushed()
        return sink.received.map { it.tag }
    }

    @Test
    fun `a tag set below the level of the sink lets its entries in and no other`() = runTest {
        val config = SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG))

        assertEquals(listOf("net"), reaching(config, LogLevel.DEBUG, "net", "db"))
    }

    @Test
    fun `a tag set above the level of the sink keeps its entries out`() = runTest {
        val config = SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.ERROR, "db" to LogLevel.OFF))

        assertEquals(listOf("app"), reaching(config, LogLevel.WARN, "net", "db", "app"))
        logger.log("db", LogLevel.WTF) { "off" }
        logger.log("net", LogLevel.ERROR) { "on" }
        val _ = logger.awaitFlushed()
        assertEquals(listOf("app", "net"), sink.received.map { it.tag })
    }

    @Test
    fun `a tag covers the names below it split at dots and no name that only starts alike`() = runTest {
        val config = SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG))

        assertEquals(
            listOf("net", "net.http", "net.http.client"),
            reaching(config, LogLevel.DEBUG, "net", "net.http", "net.http.client", "network", "my.net", "Net", "ne", ""),
        )
    }

    @Test
    fun `the longest tag that covers a name decides whatever the order of the map`() = runTest {
        val config = SinkConfig(
            LogLevel.WARN,
            tags = mapOf(
                "net.http.client" to LogLevel.DEBUG,
                "net" to LogLevel.DEBUG,
                "net.http" to LogLevel.ERROR,
            ),
        )

        assertEquals(
            listOf("net", "net.dns", "net.http.client", "net.http.client.pool"),
            reaching(
                config,
                LogLevel.DEBUG,
                "net",
                "net.dns",
                "net.http",
                "net.http.server",
                "net.http.client",
                "net.http.client.pool",
            ),
        )
    }

    @Test
    fun `a tag with an empty part is refused for a new sink and for one in the list and nothing changes`() = runTest {
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        val before = logger.config.value

        listOf("", ".", "net.", ".net", "net..http").forEach { tag ->
            val config = SinkConfig(LogLevel.OFF, tags = mapOf("db" to LogLevel.DEBUG, tag to LogLevel.DEBUG))
            val reason = "a tag needs a name in each part between dots, was \"$tag\""

            val kept = logger.configure { LoggerConfig(listOf(ConfiguredSink(sink, config))) }
            val added = logger.configure { it.copy(sinks = it.sinks + ConfiguredSink(TestSink("new"), config)) }

            assertEquals(Err(ConfigError.Invalid("test", reason)), kept)
            assertEquals(Err(ConfigError.Invalid("new", reason)), added)
        }

        assertEquals(before, logger.config.value)
        logger.tag("app").i { "still taken" }
        logger.awaitFlushed().assertSuccess()
        assertEquals(listOf("still taken"), sink.messages)
    }

    @Test
    fun `an entry whose own tag has an empty part goes by the names before it or else by the level`() = runTest {
        val config = SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG))

        assertEquals(
            listOf("net.", "net..http"),
            reaching(config, LogLevel.DEBUG, "", ".", ".net", "net.", "net..http"),
        )
    }

    @Test
    fun `each sink has its own tags`() = runTest {
        val second = TestSink("second")
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG)))
        val _ = logger.addOrFail(second, SinkConfig(LogLevel.INFO, tags = mapOf("db" to LogLevel.DEBUG)))

        logger.tag("net").d { "net" }
        logger.tag("db").d { "db" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("net"), sink.messages)
        assertEquals(listOf("db"), second.messages)
    }

    @Test
    fun `the message is built only when some sink takes the level for the tag`() {
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO, tags = mapOf("net" to LogLevel.DEBUG)))
        val _ = logger.addOrFail(TestSink("second"), SinkConfig(LogLevel.ERROR))
        val built = mutableListOf<String>()

        listOf("net", "db").forEach { tag -> logger.tag(tag).d { tag.also { built += it } } }

        assertEquals(listOf("net"), built)
    }

    @Test
    fun `a logger made before configure follows the new tags from the next entry on`() = runTest {
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        val log = logger.tag("net.http")

        log.d { "before" }
        logger.configureOrFail(sink) { it.copy(tags = mapOf("net" to LogLevel.DEBUG)) }
        log.d { "on" }
        logger.configureOrFail(sink) { it.copy(tags = mapOf("net" to LogLevel.DEBUG, "net.http" to LogLevel.WARN)) }
        log.i { "narrowed" }
        logger.configureOrFail(sink) { it.copy(tags = emptyMap()) }
        log.i { "back at the level" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("on", "back at the level"), sink.messages)
    }

    @Test
    fun `the replay of a hold goes by the tags in force when it ends`() = runTest {
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO))
        logger.holdUntilConfigured()

        logger.tag("net").d { "net" }
        logger.tag("db").d { "db" }
        logger.configureOrFail(sink) { it.copy(tags = mapOf("net" to LogLevel.DEBUG)) }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("net"), sink.messages)
    }

    @Test
    fun `more tags than the logger remembers each keep their level`() = runTest {
        val _ = logger.addOrFail(sink, SinkConfig(LogLevel.INFO, tags = mapOf("job" to LogLevel.DEBUG)))
        val tags = List(MAX_REMEMBERED_TAGS + 10) { "job.$it" }

        repeat(2) {
            tags.forEach { tag -> logger.tag(tag).d { tag } }
            logger.tag("other.$it").d { "filtered" }
        }
        val _ = logger.awaitFlushed()

        assertEquals(tags + tags, sink.messages)
    }

    @Test
    fun `tags changed after configure change nothing`() = runTest {
        val tags = mutableMapOf("net" to LogLevel.DEBUG)
        val installed = logger.addOrFail(sink, SinkConfig(LogLevel.INFO, tags = tags))

        tags["net"] = LogLevel.OFF
        logger.tag("net").d { "taken" }
        val _ = logger.awaitFlushed()

        assertEquals(listOf("taken"), sink.messages)
        assertEquals(mapOf("net" to LogLevel.DEBUG), installed.config.value.tags)
        assertEquals(mapOf("net" to LogLevel.DEBUG), logger.config.value.sinks.single().config.tags)
    }

    @Test
    fun `tags filled after configure change nothing`() = runTest {
        val tags = mutableMapOf<String, LogLevel>()
        val installed = logger.addOrFail(sink, SinkConfig(LogLevel.INFO, tags = tags))

        tags["net"] = LogLevel.DEBUG
        logger.tag("net").d { "filtered" }
        val _ = logger.awaitFlushed()

        assertEquals(emptyList(), sink.messages)
        assertEquals(emptyMap(), installed.config.value.tags)
    }

    @Test
    fun `tags that throw while they are read make configure throw and change nothing`() = runTest {
        val _ = logger.addOrFail(sink)
        val broken = object : AbstractMap<String, LogLevel>() {
            override val entries: Set<Map.Entry<String, LogLevel>>
                get() = throw IllegalStateException("changed meanwhile")
        }

        val thrown = assertFailsWith<IllegalStateException> {
            logger.configureOrFail(sink) { it.copy(level = LogLevel.OFF, tags = broken) }
        }
        logger.tag("app").i { "still taken" }
        logger.awaitFlushed().assertSuccess()

        assertContains(thrown.message.orEmpty(), "changed meanwhile")
        assertEquals(listOf("still taken"), sink.messages)
    }
}
