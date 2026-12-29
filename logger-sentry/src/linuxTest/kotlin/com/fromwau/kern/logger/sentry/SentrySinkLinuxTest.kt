package com.fromwau.kern.logger.sentry

import com.fromwau.kern.logger.CloseError
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.FlushError
import com.fromwau.kern.logger.LogEntry
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.logger.SinkError
import com.fromwau.kern.logger.SinkFailure
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import io.sentry.kotlin.multiplatform.Sentry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class SentrySinkLinuxTest {
    private val entry = LogEntry(Instant.parse("2026-08-11T12:34:56.789Z"), "app", LogLevel.ERROR, "failed")

    @Test
    fun `on Linux a write is rejected with NotEnabled even after Sentry init`() {
        Sentry.init { it.dsn = "https://key@127.0.0.1/1" }

        val written = SentrySink().write(entry, SinkConfig())
        Sentry.close()

        assertEquals(Err(SinkError.Rejected(SentryError.NotEnabled)), written)
    }

    @Test
    fun `on Linux a sink that retries loses its entries at once and holds up no close`() {
        val logger = Logger()
        val sink = SentrySink(onFailure = SinkFailure.Retry(1.minutes))
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink)), onReport = {}) }.assertSuccess()

        repeat(3) { logger.tag("app").i { "line $it" } }

        val lost = SinkError.Lost(3, SinkError.Rejected(SentryError.NotEnabled))
        assertEquals(Err(FlushError.Lost(mapOf("sentry" to lost), emptyMap())), logger.flush())
        assertEquals(Err(CloseError.Failed(mapOf("sentry" to listOf(lost)))), logger.close())
    }

    @Test
    fun `on Linux closing the sink is Ok`() {
        assertEquals(Ok(Unit), SentrySink().close())
    }

    @Test
    fun `Sentry does not send from Linux`() {
        assertFalse(SentrySink.sendsHere)
    }
}
