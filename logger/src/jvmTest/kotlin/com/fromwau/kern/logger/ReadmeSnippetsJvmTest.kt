package com.fromwau.kern.logger

import com.fromwau.kern.result.onError
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
