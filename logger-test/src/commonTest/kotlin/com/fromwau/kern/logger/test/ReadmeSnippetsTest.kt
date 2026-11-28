package com.fromwau.kern.logger.test

import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.result.assertSuccess
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsTest {
    @Test
    fun `the quick start test sees the logged message and its field`() = runTest {
        val sink = TestSink()
        val logger = Logger()
        logger.configure { LoggerConfig(listOf(ConfiguredSink(sink))) }.assertSuccess()

        logger.tag("Greeter").i("name" to "Ada") { "hello" }

        val entry = sink.awaitEntry()
        assertEquals("hello", entry.message)
        assertEquals("Ada", entry.fields["name"])
        logger.awaitClosed().assertSuccess()
    }
}
