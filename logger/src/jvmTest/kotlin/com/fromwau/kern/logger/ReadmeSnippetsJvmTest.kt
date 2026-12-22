package com.fromwau.kern.logger

import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.onError
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

// The README's snippets, kept here so they compile against the real API and do what the README says.
class ReadmeSnippetsJvmTest {
    private val printed = mutableListOf<String>()

    /** Stands in for the `println` the README's examples call, so a test can read what they print. */
    private fun println(message: String) {
        printed += message
    }

    // Shadows the global Log, so the snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = Logger()
    private val log = Log.tag("Scanner")

    @Test
    fun `the quick start logs to the platform sink and closes without losing an entry`() {
        log.i("files" to 412) { "scan complete" }
        log.d { "cache hit" }
        Log.close().onError { failed -> println("log entries lost: ${failed.errors}") }

        assertEquals(emptyList<String>(), printed)
    }

    @Test
    fun `an audit sink that waits for room loses nothing`() {
        val store = mutableListOf<String>()
        val audit = LogSink("audit", capacity = 1, drop = DropPolicy.Wait(max = 200.milliseconds)) { entry, _ ->
            store += entry.message
            Ok(Unit)
        }
        Log.configure { LoggerConfig(listOf(ConfiguredSink(audit))) }.assertSuccess()

        repeat(1_000) { log.i { "entry $it" } }

        assertEquals(Ok(Unit), Log.close())
        assertEquals(List(1_000) { "entry $it" }, store)
    }
}
