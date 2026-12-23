package com.fromwau.kern.logger.file

import com.fromwau.kern.fs.deleteRecursively
import com.fromwau.kern.fs.fileSize
import com.fromwau.kern.fs.test.scratchDir
import com.fromwau.kern.fs.writer
import com.fromwau.kern.logger.ConfiguredSink
import com.fromwau.kern.logger.LogFormat
import com.fromwau.kern.logger.LogLevel
import com.fromwau.kern.logger.Logger
import com.fromwau.kern.logger.LoggerConfig
import com.fromwau.kern.logger.PlatformSink
import com.fromwau.kern.logger.SinkConfig
import com.fromwau.kern.path.Path
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsJvmTest {
    private val dir = scratchDir()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively().assertSuccess()
    }

    private val printed = mutableListOf<String>()

    /** Stands in for the `println` the README's examples call, so a test can read what they print. */
    private fun println(message: String) {
        printed += message
    }

    // Shadows the global Log, so the snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = Logger()

    @Test
    fun `the quick start writes one JSON line to app log`() {
        // The README's Path("app.log"), placed in this test's own folder.
        val file = FileSink(Path(dir, "app.log"), format = LogFormat.JSON)
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
            .onError { error -> println("logging to the console only: $error") }

        Log.tag("App").i("version" to "1.2.0") { "started" }
        Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }

        assertEquals(emptyList<String>(), printed)
        val line = Path(dir, "app.log").lines().single()
        assertTrue("\"message\":\"started\"" in line, line)
        assertTrue("\"version\":\"1.2.0\"" in line, line)
    }

    @Test
    fun `the rolling example moves a full log to number 1`() {
        val state = dir.writer().assertSuccess()
        state.writeText("app.log", "x".repeat(9_999_999) + "\n").assertSuccess()

        val file = FileSink(state, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
        Log.configure { it.copy(sinks = it.sinks + ConfiguredSink(file)) }
            .onError { error -> println("logging to the console only: $error") }
        Log.tag("App").i { "started" }
        Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }
        state.close()

        assertEquals(emptyList<String>(), printed)
        assertEquals(listOf("started"), Path(dir, "app.log").messages())
        assertEquals(Ok(10_000_000L), Path(dir, "app.log.1").fileSize())
    }

    @Test
    fun `the setup for those coming from Logback gives each package its level`() {
        val logs = dir.writer().assertSuccess()

        val file = FileSink(logs, "app.log", rolling = Rolling(maxBytes = 10_000_000, keep = 5))
        val levels = SinkConfig(
            level = LogLevel.INFO,
            tags = mapOf("com.example.db" to LogLevel.DEBUG, "org.apache.http" to LogLevel.WARN),
        )
        Log.configure { LoggerConfig(listOf(ConfiguredSink(PlatformSink(), levels), ConfiguredSink(file, levels))) }
            .onError { error -> println("keeping the console alone: $error") }
        listOf("com.example.db.Pool", "org.apache.http.wire", "App").forEach { tag ->
            Log.tag(tag).d { "$tag debug" }
            Log.tag(tag).i { "$tag info" }
        }
        Log.close().assertSuccess()
        logs.close()

        assertEquals(emptyList<String>(), printed)
        assertEquals(
            listOf("com.example.db.Pool debug", "com.example.db.Pool info", "App info"),
            Path(dir, "app.log").messages(),
        )
    }
}
