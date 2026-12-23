package com.fromwau.kern.logger

import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

private val email = Regex("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+")

private fun String.masked(): String = replace(email, "<email>")

private fun masked(entry: LogEntry): LogEntry {
    val trace = entry.throwable?.let { "\n" + it.stackTraceToString() }.orEmpty()
    return entry.copy(
        message = (entry.message + trace).masked(),
        fields = entry.fields.mapValues { (val value) ->
            if (value == null || value is Number || value is Boolean) value else value.toString().masked()
        },
        throwable = null,
        error = when (val error = entry.error) {
            is LoginError.Locked -> error.copy(user = error.user.masked())
            else -> error
        },
    )
}

private sealed interface LoginError : ResultError {
    data class Locked(val user: String) : LoginError
}

private object UploadError {
    data object Refused : ResultError
}

// Snippets of the README and the pages that behave alike on every target.
class ReadmeSnippetsTest {
    // Shadows the global Log, so a snippet closes a logger of this test's own.
    @Suppress("PropertyName")
    private val Log = testLogger()

    @AfterTest
    fun cleanUp() = Log.removeAll()

    private class Walker(logger: Logger) {
        private val walk = logger.tag("walker.walk")
        private val read = logger.tag("walker.read")

        fun run() {
            walk.d { "visiting" }
            read.i { "reading" }
        }
    }

    @Test
    fun `a class that takes a logger logs under each of its tags`() = runTest {
        val sink = Recorder()
        val _ = Log.addOrFail(sink)

        Walker(Log).run()
        Log.awaitClosed().assertSuccess()

        assertEquals(
            listOf("walker.walk" to "visiting", "walker.read" to "reading"),
            sink.entries.map { it.tag to it.message },
        )
    }

    @Test
    fun `the masking function hides an address in every part of an entry`() = runTest {
        val remote = Recorder("remote")
        val plain = Recorder("plain")
        val uploads = ConfiguredSink(remote, transform = ::masked)
        Log.configure { LoggerConfig(listOf(ConfiguredSink(plain), uploads)) }.assertSuccess()
        val log = Log.tag("Login")

        log.e(IllegalStateException("no mail to ada@example.org"), "to" to "ada@example.org", "tries" to 3) {
            "ada@example.org failed"
        }
        log.w(LoginError.Locked("ada@example.org")) { "locked" }
        Log.awaitClosed().assertSuccess()

        val thrown = remote.entries[0]
        val typed = remote.entries[1]
        assertTrue(thrown.message.startsWith("<email> failed\n"), thrown.message)
        assertTrue("no mail to <email>" in thrown.message, thrown.message)
        assertEquals(mapOf<String, Any?>("to" to "<email>", "tries" to 3), thrown.fields)
        assertEquals(LoginError.Locked("<email>"), typed.error)
        assertFalse(remote.entries.any { "ada@" in LogFormat.JSON.render(it) })
        assertEquals("ada@example.org failed", plain.messages.first())
    }

    private class Consent(var isGiven: Boolean)

    /** Stands in for an HTTP client whose server refuses every call. */
    private class Client {
        val uploads = mutableListOf<List<String>>()

        fun upload(messages: List<String>): Boolean {
            uploads += messages
            return false
        }
    }

    @Test
    fun `a sink that asks for consent sends nothing once it is withdrawn even after its removal`() = runTest {
        val consent = Consent(isGiven = true)
        val client = Client()
        val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(1.minutes)) { entries, _ ->
            when {
                !consent.isGiven -> Ok(Unit)
                client.upload(entries.map { it.message }) -> Ok(Unit)
                else -> Err(SinkError.Dropped(UploadError.Refused))
            }
        }
        val installed = Log.addOrFail(remote)

        Log.tag("App").i { "one" }
        // Refused, so the entry waits to be tried again.
        assertTrue(Log.awaitFlushed() is Ok)
        consent.isGiven = false
        Log.removeOrFail(remote)
        Log.awaitClosed().assertSuccess()

        assertEquals(listOf(listOf("one")), client.uploads)
        assertEquals(0, installed.health.value.dropped)
    }

    @Test
    fun `a sink closed with no time and then removed writes nothing of what it had queued`() = runTest {
        val written = mutableListOf<String>()
        var isOnline = false
        val remote = LogSink("remote", onFailure = SinkFailure.Retry(1.minutes)) { entry, _ ->
            if (isOnline) {
                written += entry.message
                Ok(Unit)
            } else {
                Err(SinkError.Dropped(UploadError.Refused))
            }
        }
        val installed = Log.addOrFail(remote)
        repeat(3) { Log.tag("App").i { "line $it" } }
        assertTrue(Log.awaitFlushed() is Ok)

        val _ = installed.close(Duration.ZERO)
        isOnline = true
        Log.removeOrFail(remote)
        val closed = Log.awaitClosed()

        assertEquals(emptyList(), written)
        val errors = closed.errorOrNull()?.errors.orEmpty()
        assertEquals(SinkError.Lost(3), errors["remote"]?.last())
    }
}
