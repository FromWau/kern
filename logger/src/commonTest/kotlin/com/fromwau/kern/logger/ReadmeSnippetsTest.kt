@file:OptIn(ExperimentalAtomicApi::class)

package com.fromwau.kern.logger

import com.fromwau.kern.result.EmptyResult
import com.fromwau.kern.result.Err
import com.fromwau.kern.result.Ok
import com.fromwau.kern.result.ResultError
import com.fromwau.kern.result.assertSuccess
import com.fromwau.kern.result.errorOrNull
import com.fromwau.kern.result.onError
import com.fromwau.kern.test.support.eventually
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

    data class Status(val code: Int) : ResultError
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
    fun `with a consent and a sink for each grant nothing logged in between goes out after the next`() = runTest {
        val sent = mutableListOf<String>()
        fun sinkFor(consent: Consent) = SuspendingSink("remote", onFailure = SinkFailure.Retry(1.minutes)) { entries, _ ->
            if (consent.isGiven) sent += entries.map { it.message }
            Ok(Unit)
        }
        val first = Consent(isGiven = true)
        val before = sinkFor(first)
        val _ = Log.addOrFail(before)

        first.isGiven = false
        Log.tag("App").i { "without consent" }
        Log.removeOrFail(before)
        val _ = Log.addOrFail(sinkFor(Consent(isGiven = true)))
        Log.tag("App").i { "with consent" }
        Log.awaitClosed().assertSuccess()

        assertEquals(listOf("with consent"), sent)
    }

    @Test
    fun `a sink closed with no time and then removed writes nothing of what it had queued`() = runTest {
        val remote = Recorder(
            "remote",
            onFailure = SinkFailure.Retry(1.minutes),
            failWith = { attempt, _ -> SinkError.Dropped(UploadError.Refused).takeIf { attempt == 1 } },
        )
        val installed = Log.addOrFail(remote)
        repeat(3) { Log.tag("App").i { "line $it" } }
        // From here on the sink would take every entry it is called with.
        eventually { installed.health.value.failures == 1L && installed.isAsleep }

        val closed = installed.close(Duration.ZERO)
        Log.removeOrFail(remote)
        eventually { installed.isDone }

        // The logger's own warning about them may still go out.
        assertEquals(emptyList(), remote.entries.filter { it.tag != INTERNAL_TAG })
        val errors = closed.errorOrNull()?.errors.orEmpty()
        assertEquals(SinkError.Lost(3, SinkError.Dropped(UploadError.Refused)), errors["remote"]?.last())
    }

    /** An HTTP client whose server is [busy] until told otherwise, and then refuses every body with "bad" in it. */
    private class StatusClient {
        val busy = AtomicBoolean(true)
        val bodies = mutableListOf<List<String>>()
        val stored = mutableListOf<String>()

        fun post(messages: List<String>): Int {
            bodies += messages
            return when {
                busy.load() -> 503
                "bad" in messages -> 400
                else -> 200.also { stored += messages }
            }
        }
    }

    @Test
    fun `a server that refuses a batch for good loses that batch and gets the next`() = runTest {
        val client = StatusClient()
        val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
            when (val status = client.post(entries.map { it.message })) {
                in 200..299 -> Ok(Unit)
                400, 413 -> Err(SinkError.Rejected(UploadError.Status(status)))
                else -> Err(SinkError.Dropped(UploadError.Status(status)))
            }
        }
        val installed = Log.addOrFail(remote)
        val log = Log.tag("App")
        val banners = mutableListOf<String>()
        fun showBanner(text: String) {
            banners += text
        }

        fun show(health: SinkHealth) {
            when (val error = health.lastError) {
                is SinkError.Dropped -> showBanner("Logging failed: ${error.error}")
                is SinkError.Rejected -> showBanner("A log entry was refused: ${error.error}")
                is SinkError.TimedOut, is SinkError.Lost, SinkError.ClosedAlready, null -> Unit
            }
        }

        log.i { "bad" }
        // Busy, so the entry waits to be tried again.
        assertTrue(Log.awaitFlushed() is Ok)
        show(installed.health.value)
        client.busy.store(false)
        val flushed = Log.awaitFlushed()
        val lost = SinkError.Lost(1, installed.health.value.lastError)
        assertEquals(Err(FlushError.Lost(mapOf("remote" to lost), emptyMap())), flushed)
        show(installed.health.value)
        log.i { "good" }
        assertEquals(installed.closeFailed(lost), Log.awaitClosed())

        assertEquals(listOf(listOf("bad"), listOf("bad")), client.bodies.take(2))
        assertEquals("good", client.stored.last())
        assertEquals(
            listOf("Logging failed: Status(code=503)", "A log entry was refused: Status(code=400)"),
            banners,
        )
    }

    @Test
    fun `a sink that sends a refused batch one by one loses only the bad entry and counts it`() = runTest {
        val client = StatusClient()
        suspend fun post(entries: List<LogEntry>): EmptyResult<SinkError> =
            when (val status = client.post(entries.map { it.message })) {
                in 200..299 -> Ok(Unit)
                400, 413 -> Err(SinkError.Rejected(UploadError.Status(status)))
                else -> Err(SinkError.Dropped(UploadError.Status(status)))
            }
        val log = Log.tag("App")
        val remote = SuspendingSink("remote", onFailure = SinkFailure.Retry(atMost = 60.seconds)) { entries, _ ->
            val batch = post(entries)
            val rejection = batch.errorOrNull() as? SinkError.Rejected
            if (rejection == null || entries.size == 1) return@SuspendingSink batch
            val refused = mutableListOf<LogEntry>()
            entries.forEach { entry ->
                when (val error = post(listOf(entry)).errorOrNull()) {
                    null -> Unit
                    is SinkError.Rejected -> refused += entry
                    else -> return@SuspendingSink Err(error)
                }
            }
            if (refused.isEmpty()) Ok(Unit) else Err(rejection.copy(entries = refused))
        }
        val installed = Log.addOrFail(remote)

        listOf("good 1", "bad", "good 2").forEach { log.i { it } }
        // Busy, so the entries wait to be tried again.
        assertTrue(Log.awaitFlushed() is Ok)
        client.busy.store(false)
        val flushed = Log.awaitFlushed()
        val lost = SinkError.Lost(1, installed.health.value.lastError)
        assertEquals(Err(FlushError.Lost(mapOf("remote" to lost), emptyMap())), flushed)
        assertEquals(installed.closeFailed(lost), Log.awaitClosed())

        assertEquals(listOf("good 1", "good 2"), client.stored.take(2))
        assertEquals(1, installed.health.value.dropped)
    }

    @Test
    fun `a flush and a close name the sink that lost entries and how many`() = runTest {
        val printed = mutableListOf<String>()
        fun println(message: String) {
            printed += message
        }
        val file = Recorder(
            "file:app.log",
            onFailure = SinkFailure.Drop(Duration.ZERO),
            failWith = { attempt, _ -> SinkError.Dropped(UploadError.Refused).takeIf { attempt <= 2 } },
        )
        val installed = Log.addOrFail(file)
        repeat(2) { Log.tag("App").i { "line $it" } }
        eventually { installed.health.value.dropped == 2L }

        // Twice, as every flush tells the whole count again.
        repeat(2) {
            Log.flush().onError { error ->
                when (error) {
                    is FlushError.Lost -> error.lost.forEach { (val name = key, val lost = value) ->
                        println("$name lost ${lost.count}")
                    }
                    is FlushError.CalledFromSink, FlushError.NoRoom -> println("not flushed: $error")
                }
            }
        }
        Log.close().onError { error ->
            if (error is CloseError.Failed) {
                error.errors["file:app.log"]?.let { errors -> println("app.log: $errors") }
            }
        }

        val lost = "Lost(count=2, lastError=Dropped(error=Refused), hadNoRoom=false)"
        assertEquals(listOf("file:app.log lost 2", "file:app.log lost 2", "app.log: [$lost]"), printed)
    }

    @Test
    fun `a removed sink is waited for until it is closed and has written all`() = runTest {
        val file = Recorder("file:app.log")
        val _ = Log.addOrFail(file)
        repeat(3) { Log.tag("App").i { "line $it" } }

        val old = Log.sinks.value.single { it.sink === file }
        Log.configure { config -> config.copy(sinks = config.sinks.filter { it.sink !== file }) }.assertSuccess()
        // On a real clock, unlike that of runTest.
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(10.seconds) { old.state.first { it == SinkState.Done.Closed } }
        }

        assertEquals(SinkState.Done.Closed, old.state.value)
        assertEquals(1, file.closes)
        assertEquals(listOf("line 0", "line 1", "line 2"), file.messages)
    }

    private data object BeaconFull : ResultError

    @Test
    fun `a page that closes hands its warnings to a beacon and keeps those it had no room for`() = runTest {
        val sent = mutableListOf<String>()
        var room = 1
        fun isTooLarge(entry: LogEntry) = entry.message.length > 64 * 1024

        // Stands in for navigator.sendBeacon.
        fun beacon(entry: LogEntry): Boolean = (room > 0 && !isTooLarge(entry)).also { hasRoom ->
            if (hasRoom) {
                sent += entry.message
                room--
            }
        }
        val remote = Recorder("remote")
        val log = Log.tag("App")
        val beacons = LogSink("beacons", onFailure = SinkFailure.Retry()) { entry, _ ->
            when {
                beacon(entry) -> Ok(Unit)
                isTooLarge(entry) -> Err(SinkError.Rejected(BeaconFull))
                else -> Err(SinkError.Dropped(BeaconFull))
            }
        }
        Log.configure { config ->
            config.copy(
                sinks = config.sinks +
                    ConfiguredSink(beacons, SinkConfig(level = LogLevel.WARN)) +
                    ConfiguredSink(remote) { entry -> entry.takeIf { it.level < LogLevel.WARN } },
            )
        }.assertSuccess()

        log.i { "opened" }
        log.w { "slow" }
        log.e { "failed" }
        val flushed = Log.flush()
        assertEquals(listOf("slow"), sent.toList())
        assertEquals(
            Ok(Flushed.StillQueued(mapOf("beacons" to Pending.GaveUp(1, SinkError.Dropped(BeaconFull))))),
            flushed,
        )
        room = 1
        val _ = Log.flush()

        assertEquals(listOf("slow", "failed"), sent.toList())
        assertEquals(listOf("opened"), remote.messages)

        // One for the entry behind the large one, and one for the warning that tells of the loss.
        room = 2
        log.w { "x".repeat(64 * 1024 + 1) }
        log.w { "behind it" }
        val _ = Log.flush()

        assertEquals("behind it", sent.last())
        assertEquals(1, Log.sinks.value.single { it.name == "beacons" }.health.value.dropped)
    }
}
